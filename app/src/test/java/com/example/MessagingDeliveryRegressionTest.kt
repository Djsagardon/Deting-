package com.example

import com.example.data.model.ChatMessage
import com.example.data.model.ChatMessageParser
import com.example.util.BondlyCallableFallbackPolicy
import com.example.util.BondlyMatchKeyHelper
import com.google.firebase.Timestamp
import com.google.firebase.functions.FirebaseFunctionsException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Date

/**
 * Regression tests for Bondly real-time messaging delivery, defensive Firestore
 * message parsing, deduplication, 200-char match preview bounding, and Spark-plan
 * Cloud Function fallback classification.
 */
class MessagingDeliveryRegressionTest {

    @Test
    fun parser_handlesMissingLocalTimestampByFallingBackToCreatedAt() {
        val serverTime = Timestamp(Date(1_765_000_000_000L))
        val parsed = ChatMessageParser.fromMap(
            docId = "msg_legacy_1",
            data = mapOf(
                "matchId" to "userA_userB",
                "senderId" to "userA",
                "text" to "Hello from Cloud Function or legacy client",
                "status" to "sent",
                "createdAt" to serverTime
            )
        )

        assertNotNull("Message without localTimestamp must NOT be dropped", parsed)
        assertEquals("msg_legacy_1", parsed!!.id)
        assertEquals("userA", parsed.senderId)
        assertEquals(1_765_000_000_000L, parsed.localTimestamp)
        assertEquals(1_765_000_000_000L, ChatMessageParser.effectiveTimestampMillis(parsed))
        assertEquals("sent", parsed.status)
    }

    @Test
    fun parser_coercesDoubleTimestampsAndUnknownStatusesSafely() {
        val parsed = ChatMessageParser.fromMap(
            docId = "msg_num_1",
            data = mapOf(
                "id" to "msg_num_1",
                "matchId" to "userA_userB",
                "senderId" to "userB",
                "text" to "Hi!",
                "status" to "UNKNOWN_CUSTOM",
                "localTimestamp" to 1_765_000_123_456.0,
                "deletedFor" to listOf("userC", 42, "")
            )
        )

        assertNotNull(parsed)
        assertEquals(1_765_000_123_456L, parsed!!.localTimestamp)
        assertEquals("sent", parsed.status)
        assertEquals(listOf("userC"), parsed.deletedFor)
    }

    @Test
    fun parser_rejectsMalformedMessageWithoutSenderId() {
        val parsed = ChatMessageParser.fromMap(
            docId = "bad_doc",
            data = mapOf(
                "matchId" to "userA_userB",
                "text" to "Orphan text"
            )
        )
        assertNull(parsed)
    }

    @Test
    fun sortAndDeduplicate_ordersChronologicallyRemovesDuplicatesAndRespectsDeletedFor() {
        val m1 = ChatMessage(
            id = "m1",
            matchId = "a_b",
            senderId = "userA",
            text = "First",
            localTimestamp = 1000L
        )
        val m2Duplicate1 = ChatMessage(
            id = "m2",
            matchId = "a_b",
            senderId = "userB",
            text = "Second",
            localTimestamp = 2000L
        )
        val m2Duplicate2 = ChatMessage(
            id = "m2",
            matchId = "a_b",
            senderId = "userB",
            text = "Second",
            localTimestamp = 2000L
        )
        val m3HiddenForUserA = ChatMessage(
            id = "m3",
            matchId = "a_b",
            senderId = "userA",
            text = "Hidden for A only",
            deletedFor = listOf("userA"),
            localTimestamp = 3000L
        )
        val m4ServerOnlyTs = ChatMessage(
            id = "m4",
            matchId = "a_b",
            senderId = "userB",
            text = "Server timestamp only",
            localTimestamp = 0L,
            createdAt = Timestamp(Date(1500L))
        )

        val resultForA = ChatMessageParser.sortAndDeduplicate(
            messages = listOf(m3HiddenForUserA, m2Duplicate1, m1, m4ServerOnlyTs, m2Duplicate2),
            viewerUid = "userA"
        )
        assertEquals(listOf("m1", "m4", "m2"), resultForA.map { it.id })

        val resultForB = ChatMessageParser.sortAndDeduplicate(
            messages = listOf(m3HiddenForUserA, m2Duplicate1, m1, m4ServerOnlyTs, m2Duplicate2),
            viewerUid = "userB"
        )
        assertEquals(listOf("m1", "m4", "m2", "m3"), resultForB.map { it.id })
    }

    @Test
    fun previewTextForMatch_boundsLongMessagesUnderFirestoreRulesLimit() {
        val longMessage = "A".repeat(3500) + "\nSecond line"
        val preview = ChatMessageParser.previewTextForMatch(longMessage, "")
        assertEquals(200, preview.length)
        assertFalse(preview.contains("\n"))

        val photoPreview = ChatMessageParser.previewTextForMatch("", "https://i.ibb.co/x/photo.jpg")
        assertEquals("Photo", photoPreview)
    }

    @Test
    fun callableFallbackPolicy_fallsBackOnTransportPermissionDeniedButSurfacesBusinessErrors() {
        // Spark plan / undeployed callable transport errors must fall back to Firestore path
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.NOT_FOUND,
                "NOT_FOUND"
            )
        )
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.PERMISSION_DENIED,
                "PERMISSION_DENIED"
            )
        )
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.UNIMPLEMENTED,
                "UNIMPLEMENTED"
            )
        )

        // Explicit business validation rejections from a deployed function must surface cleanly
        assertTrue(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED,
                "Daily message limit reached (20 messages/day)."
            )
        )
        assertTrue(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.PERMISSION_DENIED,
                "You cannot message a blocked user."
            )
        )
    }

    @Test
    fun canonicalMatchId_isSymmetricRegardlessOfSenderAndReceiverOrder() {
        val ab = BondlyMatchKeyHelper.canonicalMatchId("uid_alpha", "uid_zeta")
        val ba = BondlyMatchKeyHelper.canonicalMatchId("uid_zeta", "uid_alpha")
        assertEquals("uid_alpha_uid_zeta", ab)
        assertEquals(ab, ba)
    }
}
