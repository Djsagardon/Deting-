package com.example

import com.example.data.model.NotificationParser
import com.example.data.repository.BondlyRepository
import com.example.util.ForegroundNotificationPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for FCM token rotation, duplicate tray suppression after FCM dispatch,
 * and notification parsing preserving unread inbox history.
 */
class FcmNotificationReliabilityTest {

    @Test
    fun computeRotatedTokens_removesOnlyPreviousDeviceTokenAndPreservesOtherDevices() {
        val result = BondlyRepository.computeRotatedTokens(
            existingTokens = listOf("other_phone", "old_this_device", "tablet_token"),
            newToken = "new_this_device",
            previousDeviceToken = "old_this_device"
        )
        assertEquals(listOf("other_phone", "tablet_token", "new_this_device"), result)
    }

    @Test
    fun computeRotatedTokens_preservesTokenWhenPreviousEqualsNewAndDeduplicates() {
        val result = BondlyRepository.computeRotatedTokens(
            existingTokens = listOf("other_phone", " tok_same ", "tok_same"),
            newToken = "tok_same",
            previousDeviceToken = "tok_same"
        )
        assertEquals(listOf("other_phone", "tok_same"), result)
    }

    @Test
    fun computeRotatedTokens_handlesNullPreviousAndEnforcesMax20Cap() {
        val manyTokens = (1..22).map { "tok_$it" }
        val result = BondlyRepository.computeRotatedTokens(
            existingTokens = manyTokens,
            newToken = "tok_new",
            previousDeviceToken = null,
            maxTokens = 20
        )
        assertEquals(20, result.size)
        assertEquals("tok_new", result.last())
        assertTrue(result.contains("tok_22"))
        assertFalse(result.contains("tok_1"))
    }

    @Test
    fun shouldSuppressTrayNotification_blocksDuplicateAfterFcmDispatchOrDelivery() {
        assertTrue(
            ForegroundNotificationPolicy.shouldSuppressTrayNotification(
                alreadyDisplayedOrDelivered = false,
                pushDispatched = true,
                deliveryStatus = "saved"
            )
        )
        assertTrue(
            ForegroundNotificationPolicy.shouldSuppressTrayNotification(
                alreadyDisplayedOrDelivered = false,
                pushDispatched = false,
                deliveryStatus = "queued"
            )
        )
        assertTrue(
            ForegroundNotificationPolicy.shouldSuppressTrayNotification(
                alreadyDisplayedOrDelivered = false,
                pushDispatched = false,
                deliveryStatus = "QUEUED"
            )
        )
        assertTrue(
            ForegroundNotificationPolicy.shouldSuppressTrayNotification(
                alreadyDisplayedOrDelivered = true,
                pushDispatched = false,
                deliveryStatus = "saved"
            )
        )
        assertFalse(
            ForegroundNotificationPolicy.shouldSuppressTrayNotification(
                alreadyDisplayedOrDelivered = false,
                pushDispatched = false,
                deliveryStatus = "saved"
            )
        )
    }

    @Test
    fun notificationParser_preservesUnreadInboxStateWhenFcmAlreadyDispatched() {
        val parsed = NotificationParser.fromMap(
            docId = "chat_msg_1",
            raw = mapOf(
                "userId" to "uid_target",
                "title" to "Aarav",
                "message" to "Hello!",
                "type" to "chat",
                "targetId" to "match_1",
                "senderId" to "uid_sender",
                "read" to false,
                "delivered" to false,
                "pushDispatched" to true,
                "deliveryStatus" to "queued"
            )
        )
        assertEquals("chat_msg_1", parsed.id)
        assertEquals("match_1", parsed.targetId)
        assertFalse(parsed.read)
        assertFalse(parsed.delivered)
        assertTrue(parsed.pushDispatched)
        assertEquals("queued", parsed.deliveryStatus)
    }

    @Test
    fun buildProfileSavePayloadWithoutTokens_omitsFcmTokensFieldCompletely() {
        val profile = com.example.data.model.UserProfile(
            userId = "uid_123",
            memberId = "BD123456",
            displayName = "Priya",
            fcmTokens = listOf("stale_unregistered_token", "other_device_token")
        )
        val payload = BondlyRepository.buildProfileSavePayloadWithoutTokens(profile)
        assertFalse(payload.containsKey("fcmTokens"))
        assertEquals("uid_123", payload["userId"])
        assertEquals("BD123456", payload["memberId"])
        assertEquals("Priya", payload["displayName"])
    }

    @Test
    fun shouldClearPendingToken_clearsOnlyWhenPendingMatchesSyncedToken() {
        val svc = com.example.service.BondlyFirebaseMessagingService.Companion
        assertTrue(svc.shouldClearPendingToken("tok_a", "tok_a"))
        assertTrue(svc.shouldClearPendingToken(" tok_a ", "tok_a"))
        // Newer token arrived via onNewToken() while tok_a was in flight -> MUST NOT clear!
        assertFalse(svc.shouldClearPendingToken("tok_b_newer", "tok_a"))
        assertFalse(svc.shouldClearPendingToken(null, "tok_a"))
        assertFalse(svc.shouldClearPendingToken("", "tok_a"))
    }

    @Test
    fun shouldUsePendingTokenFallback_rejectsAlreadySyncedOrEmptyPendingTokens() {
        val svc = com.example.service.BondlyFirebaseMessagingService.Companion
        assertTrue(svc.shouldUsePendingTokenFallback("tok_new", "tok_old"))
        assertTrue(svc.shouldUsePendingTokenFallback("tok_new", null))
        assertFalse(svc.shouldUsePendingTokenFallback("tok_old", "tok_old"))
        assertFalse(svc.shouldUsePendingTokenFallback(" tok_old ", "tok_old"))
        assertFalse(svc.shouldUsePendingTokenFallback("", "tok_old"))
        assertFalse(svc.shouldUsePendingTokenFallback(null, null))
    }

    @Test
    fun computeRotatedTokens_multiDeviceSequentialRotationsKeepValidDevicesOnly() {
        val initial = listOf("phone_1_v1", "tablet_1_v1")
        val afterPhoneRotation = BondlyRepository.computeRotatedTokens(
            existingTokens = initial,
            newToken = "phone_1_v2",
            previousDeviceToken = "phone_1_v1"
        )
        assertEquals(listOf("tablet_1_v1", "phone_1_v2"), afterPhoneRotation)

        val afterTabletRotation = BondlyRepository.computeRotatedTokens(
            existingTokens = afterPhoneRotation,
            newToken = "tablet_1_v2",
            previousDeviceToken = "tablet_1_v1"
        )
        assertEquals(listOf("phone_1_v2", "tablet_1_v2"), afterTabletRotation)
    }
}
