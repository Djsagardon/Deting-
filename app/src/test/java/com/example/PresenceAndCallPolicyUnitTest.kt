package com.example

import com.example.data.model.PublicUserIndex
import com.example.data.model.UserProfile
import com.example.data.webrtc.CallSignalingPolicy
import com.example.data.webrtc.IceCandidateDeduplicator
import com.example.util.PresencePolicy
import com.example.util.RecipientOfflineException
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

class PresenceAndCallPolicyUnitTest {

    @Test
    fun presence_returnsOnlineOnlyWithFreshHeartbeat() {
        val now = 1_700_000_000_000L
        assertTrue(PresencePolicy.isActuallyOnline(true, now - 10_000L, now))
        assertTrue(PresencePolicy.isActuallyOnline(true, now - 74_999L, now))
        assertTrue(PresencePolicy.isActuallyOnline(true, now + 5_000L, now)) // tiny benign skew
    }

    @Test
    fun presence_rejectsOfflineNullZeroExpiredAndFutureSkewedTimestamps() {
        val now = 1_700_000_000_000L
        assertFalse(PresencePolicy.isActuallyOnline(false, now - 5_000L, now))
        assertFalse(PresencePolicy.isActuallyOnline(true, null, now))
        assertFalse(PresencePolicy.isActuallyOnline(true, 0L, now))
        assertFalse(PresencePolicy.isActuallyOnline(true, -1_000L, now))
        assertFalse(PresencePolicy.isActuallyOnline(true, now - 75_000L, now))
        assertFalse(PresencePolicy.isActuallyOnline(true, now - 600_000L, now))
        assertFalse(PresencePolicy.isActuallyOnline(true, now + 301_000L, now))
    }

    @Test
    fun modelOnlineProperties_rejectNullLastActiveAt() {
        val profile = UserProfile(isOnline = true, lastActiveAt = null, fcmTokens = listOf("stale-token"))
        val publicUser = PublicUserIndex(isOnline = true, lastActiveAt = null)
        assertFalse(profile.isCurrentlyOnline)
        assertFalse(publicUser.isCurrentlyOnline)

        val freshTs = Timestamp(Date(System.currentTimeMillis() - 5_000L))
        assertTrue(profile.copy(lastActiveAt = freshTs).isCurrentlyOnline)
        assertTrue(publicUser.copy(lastActiveAt = freshTs).isCurrentlyOnline)
    }

    @Test
    fun offlineCallMessage_isEnglishOnlyAndIncludesRecipientName() {
        assertEquals(
            "Rahul is currently offline. Unable to place a call right now.",
            PresencePolicy.offlineCallMessage("Rahul")
        )
        assertEquals(
            "Ananya is currently offline. Unable to place a call right now.",
            PresencePolicy.offlineCallMessage(" Ananya ")
        )
        assertEquals(
            "This user is currently offline. Unable to place a call right now.",
            PresencePolicy.offlineCallMessage("   ")
        )
        val ex = RecipientOfflineException("Priya")
        assertEquals("Priya is currently offline. Unable to place a call right now.", ex.message)
        assertFalse(Regex("[\\u0980-\\u09FF]").containsMatchIn(ex.message.orEmpty()))
    }

    @Test
    fun offlineCallNotificationId_deduplicatesWithinMinuteAndSeparatesAcrossBuckets() {
        val base = 1_700_000_040_000L // within a single 60s bucket
        val id1 = PresencePolicy.offlineCallNotificationId("caller1", "recv1", base)
        val id2 = PresencePolicy.offlineCallNotificationId("caller1", "recv1", base + 15_000L)
        val nextBucket = PresencePolicy.offlineCallNotificationId("caller1", "recv1", base + 65_000L)
        val reverseDir = PresencePolicy.offlineCallNotificationId("recv1", "caller1", base)

        assertEquals(id1, id2)
        assertNotEquals(id1, nextBucket)
        assertNotEquals(id1, reverseDir)
    }

    @Test
    fun callExpiryHelpers_detectStaleRingingAndOrphanedActiveCalls() {
        val now = 1_700_000_000_000L
        assertFalse(PresencePolicy.isRingingCallExpired(null, now))
        assertFalse(PresencePolicy.isRingingCallExpired(now - 30_000L, now))
        assertTrue(PresencePolicy.isRingingCallExpired(now - 76_000L, now))

        assertFalse(PresencePolicy.isActiveCallOrphaned(null, now))
        assertFalse(PresencePolicy.isActiveCallOrphaned(now - 60_000L, now))
        assertTrue(PresencePolicy.isActiveCallOrphaned(now - (2L * 60L * 60L * 1000L + 1_000L), now))
    }

    @Test
    fun iceCandidateDeduplicator_rejectsBlankAndDuplicateSdpContent() {
        val dedup = IceCandidateDeduplicator()
        assertFalse(dedup.markIfNew("0", 0, ""))
        assertFalse(dedup.markIfNew("0", 0, "   "))
        assertTrue(dedup.markIfNew("0", 0, "candidate:1 1 UDP 2122252543 192.0.2.1 54400 typ host"))
        // Same SDP content with different whitespace or re-emitted under a new Firestore doc ID
        assertFalse(dedup.markIfNew("0", 0, "candidate:1 1 UDP 2122252543 192.0.2.1 54400 typ host "))
        // Distinct candidate on same m-line is accepted
        assertTrue(dedup.markIfNew("0", 0, "candidate:2 1 UDP 1686052607 203.0.113.5 54401 typ srflx"))
        assertEquals(2, dedup.size())

        dedup.clear()
        assertEquals(0, dedup.size())
        assertTrue(dedup.markIfNew("0", 0, "candidate:1 1 UDP 2122252543 192.0.2.1 54400 typ host"))
    }

    @Test
    fun callSignalingPolicy_validatesOffersAnswersAndTerminalStatuses() {
        assertFalse(CallSignalingPolicy.shouldProcessRemoteOffer("", null))
        assertFalse(CallSignalingPolicy.shouldProcessRemoteOffer("  ", "v=0"))
        assertTrue(CallSignalingPolicy.shouldProcessRemoteOffer("v=0\r\nice-ufrag:A", null))
        assertFalse(CallSignalingPolicy.shouldProcessRemoteOffer("v=0\r\nice-ufrag:A", "v=0\r\nice-ufrag:A"))
        // ICE restart offer with new ufrag must be accepted
        assertTrue(CallSignalingPolicy.shouldProcessRemoteOffer("v=0\r\nice-ufrag:B", "v=0\r\nice-ufrag:A"))

        assertFalse(CallSignalingPolicy.shouldProcessRemoteAnswer(null, null))
        assertTrue(CallSignalingPolicy.shouldProcessRemoteAnswer("v=0\r\nans:1", null))
        assertFalse(CallSignalingPolicy.shouldProcessRemoteAnswer("v=0\r\nans:1", "v=0\r\nans:1"))
        assertTrue(CallSignalingPolicy.shouldProcessRemoteAnswer("v=0\r\nans:2", "v=0\r\nans:1"))

        assertTrue(CallSignalingPolicy.isTerminalStatus("ended"))
        assertTrue(CallSignalingPolicy.isTerminalStatus("REJECTED"))
        assertTrue(CallSignalingPolicy.isTerminalStatus("missed"))
        assertTrue(CallSignalingPolicy.isTerminalStatus("busy"))
        assertTrue(CallSignalingPolicy.isTerminalStatus("timeout"))
        assertTrue(CallSignalingPolicy.isTerminalStatus("failed"))
        assertFalse(CallSignalingPolicy.isTerminalStatus("ringing"))
        assertFalse(CallSignalingPolicy.isTerminalStatus("accepted"))
        assertFalse(CallSignalingPolicy.isTerminalStatus("active"))
    }
}
