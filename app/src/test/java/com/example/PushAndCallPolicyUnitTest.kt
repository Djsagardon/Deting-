package com.example

import com.example.data.model.NotificationItem
import com.example.data.model.NotificationParser
import com.example.service.BondlyNotificationManager
import com.example.util.ForegroundNotificationPolicy
import com.example.util.NotificationExpirationPolicy
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class PushAndCallPolicyUnitTest {

    @Test
    fun foregroundNotificationPolicy_suppressesAllOrdinaryAndForegroundCalls_postsInBackground() {
        val ordinaryTypes = listOf(
            "chat",
            "message",
            "match_request",
            "match",
            "match_accepted",
            "match_rejected",
            "missed_call",
            "admin_announcement",
            "welcome",
            "system",
            "safety"
        )
        for (type in ordinaryTypes) {
            assertFalse(
                "Foreground must suppress tray notification for $type",
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = true,
                    type = type,
                    targetId = "target_123"
                )
            )
            assertTrue(
                "Background must post tray notification for $type",
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = false,
                    type = type,
                    targetId = "target_123"
                )
            )
        }

        for (callType in listOf("call", "voice_call", "video_call")) {
            assertFalse(
                "Foreground uses IncomingCallDialog instead of tray alert for $callType",
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = true,
                    type = callType,
                    targetId = "call_1"
                )
            )
            assertTrue(
                "Background/killed app must post incoming call notification for $callType",
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = false,
                    type = callType,
                    targetId = "call_1"
                )
            )
        }

        assertFalse(
            ForegroundNotificationPolicy.shouldPostSystemNotification(
                isAppInForeground = false,
                type = "call_cancel",
                targetId = "call_1"
            )
        )
        assertFalse(
            ForegroundNotificationPolicy.shouldPostSystemNotification(
                isAppInForeground = true,
                type = "call_cancel",
                targetId = "call_1"
            )
        )
    }

    @Test
    fun resolveChannelId_routesToUpdatedChannelsIncludingV2CallChannel() {
        assertEquals(
            BondlyNotificationManager.CHANNEL_CALLS,
            BondlyNotificationManager.resolveChannelId("voice_call")
        )
        assertEquals("bondly_calls_v2_channel", BondlyNotificationManager.resolveChannelId("video_call"))
        assertEquals("bondly_calls_v2_channel", BondlyNotificationManager.resolveChannelId("call"))
        assertEquals("bondly_calls_v2_channel", BondlyNotificationManager.resolveChannelId("call_cancel"))
        assertEquals(
            BondlyNotificationManager.CHANNEL_MISSED_CALLS,
            BondlyNotificationManager.resolveChannelId("missed_call")
        )
        assertNotEquals(
            BondlyNotificationManager.CHANNEL_CALLS,
            BondlyNotificationManager.resolveChannelId("missed_call")
        )

        assertEquals(
            BondlyNotificationManager.CHANNEL_MESSAGES,
            BondlyNotificationManager.resolveChannelId("chat")
        )
        assertEquals(
            BondlyNotificationManager.CHANNEL_MESSAGES,
            BondlyNotificationManager.resolveChannelId("message")
        )
        assertEquals(
            BondlyNotificationManager.CHANNEL_MATCHES,
            BondlyNotificationManager.resolveChannelId("match_request")
        )
        assertEquals(
            BondlyNotificationManager.CHANNEL_MATCHES,
            BondlyNotificationManager.resolveChannelId("match_accepted")
        )
        assertEquals(
            BondlyNotificationManager.CHANNEL_ANNOUNCEMENTS,
            BondlyNotificationManager.resolveChannelId("admin_announcement")
        )
        assertEquals(
            BondlyNotificationManager.CHANNEL_GENERAL,
            BondlyNotificationManager.resolveChannelId("welcome")
        )
        assertEquals(
            BondlyNotificationManager.CHANNEL_GENERAL,
            BondlyNotificationManager.resolveChannelId("unknown_type")
        )
    }

    @Test
    fun callNotificationId_isDeterministicBoundedAndDistinctPerCallId() {
        val idA1 = BondlyNotificationManager.callNotificationId("call_abc_123")
        val idA2 = BondlyNotificationManager.callNotificationId(" call_abc_123 ")
        val idB = BondlyNotificationManager.callNotificationId("call_xyz_789")

        assertEquals(idA1, idA2)
        assertNotEquals(idA1, idB)
        assertTrue(idA1 in 1_000..900_999)
        assertTrue(idB in 1_000..900_999)
    }

    @Test
    fun notificationParser_andExpirationPolicy_handleWelcomeAdminAndCallItemsSafely() {
        val now = 1_750_000_000_000L
        assertEquals("welcome_user42", NotificationExpirationPolicy.welcomeNotificationId(" user42 "))

        val parsedAdmin = NotificationParser.fromMap(
            "notif_1",
            mapOf(
                "userId" to "user42",
                "title" to "Official Notice",
                "body" to "Stay safe on Bondly",
                "type" to "admin_announcement",
                "read" to false,
                "delivered" to false,
                "createdAt" to Timestamp(Date(now))
            )
        )
        assertEquals("notif_1", parsedAdmin.id)
        assertEquals("Stay safe on Bondly", parsedAdmin.message)
        assertFalse(NotificationExpirationPolicy.isExpired(parsedAdmin, now + 10_000L))
        assertTrue(
            NotificationExpirationPolicy.isExpired(
                parsedAdmin,
                now + NotificationExpirationPolicy.EXPIRATION_DURATION_MS + 1_000L
            )
        )

        val matchItem = NotificationItem(
            id = "notif_match_1",
            type = "match_accepted",
            neverExpires = true,
            createdAt = Timestamp(Date(now))
        )
        assertFalse(
            NotificationExpirationPolicy.isExpired(
                matchItem,
                now + NotificationExpirationPolicy.EXPIRATION_DURATION_MS * 30L
            )
        )
    }
}
