package com.example

import com.example.data.model.Match
import com.example.data.model.MatchRequestParser
import com.example.util.BondlyCallableFallbackPolicy
import com.example.util.BondlyMatchKeyHelper
import com.google.firebase.Timestamp
import com.google.firebase.firestore.util.CustomClassMapper
import com.google.firebase.functions.FirebaseFunctionsException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MatchAcceptanceRegressionTest {

    @Test
    fun undeployedCloudFunctionNotFound_mustFallbackToFirestoreInsteadOfFailingWithNotFound() {
        // Exact error thrown by Firebase Functions SDK when respondToMatchRequest returns HTTP 404
        assertTrue(
            BondlyCallableFallbackPolicy.isUndeployedOrTransportError(
                FirebaseFunctionsException.Code.NOT_FOUND,
                "NOT_FOUND"
            )
        )
        assertFalse(
            "NOT_FOUND must NEVER short-circuit acceptMatchRequest — must fall back to Firestore",
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.NOT_FOUND,
                "NOT_FOUND"
            )
        )
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.NOT_FOUND,
                "Match request not found."
            )
        )
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.UNAVAILABLE,
                "Service unavailable"
            )
        )
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.UNIMPLEMENTED,
                "UNIMPLEMENTED"
            )
        )
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.INTERNAL,
                "INTERNAL"
            )
        )
    }

    @Test
    fun deployedCloudFunctionBusinessErrors_withRealMessage_surfaceDirectly() {
        assertTrue(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.PERMISSION_DENIED,
                "Cannot accept request from a blocked user."
            )
        )
        assertTrue(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.FAILED_PRECONDITION,
                "Match request was already rejected."
            )
        )
        assertTrue(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.ALREADY_EXISTS,
                "You are already matched with Priya."
            )
        )
        assertTrue(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.RESOURCE_EXHAUSTED,
                "Daily message limit reached (20/20)."
            )
        )
        // Raw transport status name without a real business message must still fall back safely
        assertFalse(
            BondlyCallableFallbackPolicy.shouldSurfaceBusinessError(
                FirebaseFunctionsException.Code.PERMISSION_DENIED,
                "PERMISSION_DENIED"
            )
        )
    }

    @Test
    fun canonicalMatchAndRequestIds_areDeterministicAndPreventDuplicates() {
        assertEquals("uidA_uidB", BondlyMatchKeyHelper.canonicalMatchId("uidA", "uidB"))
        assertEquals("uidA_uidB", BondlyMatchKeyHelper.canonicalMatchId("uidB", "uidA"))
        assertEquals("sender1_receiver2", BondlyMatchKeyHelper.canonicalRequestId("sender1", "receiver2"))
    }

    @Test
    fun missingPublicProfile_fallsBackToVerifiedMatchRequestSenderFields() {
        // Legacy user or Admin sender without a public_profiles doc still resolves clean display info
        val req = MatchRequestParser.fromMap(
            "adminUid_userUid",
            mapOf(
                "senderId" to "adminUid",
                "receiverId" to "userUid",
                "senderName" to "Aarav Admin",
                "senderPhotoUrl" to "https://i.ibb.co/admin.jpg",
                "status" to "pending"
            )
        )

        val resolvedName = BondlyMatchKeyHelper.resolveParticipantDisplayName(
            profileName = null,
            fallbackName = req.senderName
        )
        val resolvedPhoto = BondlyMatchKeyHelper.resolveParticipantPhotoUrl(
            profilePhotos = null,
            fallbackPhoto = req.senderPhotoUrl
        )
        assertEquals("Aarav Admin", resolvedName)
        assertEquals("https://i.ibb.co/admin.jpg", resolvedPhoto)

        // Blank profile & blank fallback still produces safe bounded label
        assertEquals(
            "Mini Match Member",
            BondlyMatchKeyHelper.resolveParticipantDisplayName(profileName = "   ", fallbackName = "")
        )
        val longName = "A".repeat(120)
        assertEquals(80, BondlyMatchKeyHelper.resolveParticipantDisplayName(longName, null).length)
    }

    @Test
    fun matchModel_deserializesCleanlyViaCustomClassMapper() {
        val now = Timestamp.now()
        val matchMap = mapOf<String, Any?>(
            "id" to "uidA_uidB",
            "user1Id" to "uidA",
            "user2Id" to "uidB",
            "user1Name" to "Aarav",
            "user2Name" to "Priya",
            "user1Photo" to "https://i.ibb.co/a.jpg",
            "user2Photo" to "https://i.ibb.co/p.jpg",
            "users" to listOf("uidA", "uidB"),
            "lastMessage" to "",
            "lastMessageSenderId" to "",
            "lastMessageTimestamp" to now,
            "unreadCounts" to mapOf("uidA" to 0L, "uidB" to 0L),
            "createdAt" to now
        )
        val parsed = CustomClassMapper.convertToCustomClass(matchMap, Match::class.java, null)
        assertNotNull(parsed)
        assertEquals("uidA_uidB", parsed.id)
        assertEquals(listOf("uidA", "uidB"), parsed.users)
        assertEquals(0, parsed.unreadCountFor("uidA"))
        assertEquals(0, parsed.unreadCountFor("uidB"))
        assertFalse(parsed.hasRealMessage())
    }
}
