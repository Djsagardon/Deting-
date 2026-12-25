package com.example

import android.app.NotificationManager
import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.example.data.model.CallSession
import com.example.data.model.MatchRequest
import com.example.data.model.MatchRequestParser
import com.example.data.model.NotificationItem
import com.example.data.model.NotificationParser
import com.example.data.model.PublicUserIndex
import com.example.data.model.Report
import com.example.data.model.UserProfile
import com.example.service.BondlyNotificationManager
import com.google.firebase.Timestamp
import com.google.firebase.firestore.util.CustomClassMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class NotificationRegressionTest {

    // -------------------------------------------------------------------------
    // 1. User-to-User Match Request & Notification Regression Tests
    // -------------------------------------------------------------------------

    @Test
    fun userToUserMatchRequestNotification_deserializesViaCustomClassMapperWithoutCrash() {
        val now = Timestamp.now()
        val doc = mapOf<String, Any?>(
            "id" to "notif_match_req_001",
            "userId" to "recipient_uid",
            "title" to "New Match Request",
            "message" to "Aarav sent you a match request.",
            "type" to "match_request",
            "targetId" to "sender_uid",
            "senderName" to "Aarav",
            "senderPhotoUrl" to "https://example.com/aarav.jpg",
            "actionStatus" to "pending",
            "read" to false,
            "delivered" to false,
            "deliveryStatus" to "saved",
            "createdAt" to now
        )

        val parsed = CustomClassMapper.convertToCustomClass(doc, NotificationItem::class.java, null)
        assertNotNull(parsed)
        assertEquals("notif_match_req_001", parsed.id)
        assertEquals("recipient_uid", parsed.userId)
        assertEquals("match_request", parsed.type)
        assertEquals("sender_uid", parsed.targetId)
        assertEquals("pending", parsed.actionStatus)
        assertFalse(parsed.read)
        assertFalse(parsed.isRead)
        assertFalse(parsed.delivered)
        assertFalse(parsed.isDelivered)
        assertEquals("Aarav sent you a match request.", parsed.body)
        assertEquals(now, parsed.timestamp)
    }

    @Test
    fun userToUserMatchRequestNotification_parsesViaNotificationParser() {
        val now = Timestamp.now()
        val doc = mapOf<String, Any?>(
            "userId" to "recipient_uid",
            "title" to "New Match Request",
            "message" to "Priya sent you a match request.",
            "type" to "match_request",
            "targetId" to "sender_priya",
            "senderName" to "Priya",
            "senderPhotoUrl" to "https://example.com/priya.jpg",
            "actionStatus" to "pending",
            "read" to false,
            "delivered" to false,
            "deliveryStatus" to "saved",
            "createdAt" to now
        )

        val parsed = NotificationParser.fromMap("doc_req_99", doc)
        assertEquals("doc_req_99", parsed.id)
        assertEquals("recipient_uid", parsed.userId)
        assertEquals("match_request", parsed.type)
        assertEquals("sender_priya", parsed.targetId)
        assertEquals("Priya", parsed.senderName)
        assertEquals("pending", parsed.actionStatus)
        assertFalse(parsed.isRead)
        assertFalse(parsed.isDelivered)
        assertEquals(now, parsed.createdAt)
    }

    @Test
    fun userToUserMatchRequestDocument_parsesCurrentAndLegacyFormats() {
        val now = Timestamp.now()
        val currentDoc = mapOf<String, Any?>(
            "id" to "sender_a_recipient_b",
            "senderId" to "sender_a",
            "receiverId" to "recipient_b",
            "senderName" to "Aarav",
            "senderPhotoUrl" to "https://example.com/a.jpg",
            "senderAge" to 26L,
            "senderCity" to "Bengaluru",
            "senderBio" to "Coffee & travel",
            "status" to "pending",
            "createdAt" to now,
            "updatedAt" to now
        )

        val mapperParsed = CustomClassMapper.convertToCustomClass(currentDoc, MatchRequest::class.java, null)
        assertEquals("sender_a", mapperParsed.senderId)
        assertEquals(26, mapperParsed.senderAge)

        val malformedLegacyDoc = mapOf<String, Any?>(
            "fromUserId" to "legacy_sender",
            "toUserId" to "recipient_b",
            "senderName" to null,
            "senderAge" to "29",
            "status" to null,
            "timestamp" to 1710000000000L
        )
        val parserResult = MatchRequestParser.fromMap("legacy_req_1", malformedLegacyDoc)
        assertEquals("legacy_req_1", parserResult.id)
        assertEquals("legacy_sender", parserResult.senderId)
        assertEquals("recipient_b", parserResult.receiverId)
        assertEquals("", parserResult.senderName)
        assertEquals(29, parserResult.senderAge)
        assertEquals("pending", parserResult.status)
        assertNotNull(parserResult.createdAt)
    }

    // -------------------------------------------------------------------------
    // 2. Admin-to-User Notification & Broadcast Regression Tests
    // -------------------------------------------------------------------------

    @Test
    fun adminToUserNotification_deserializesViaCustomClassMapperWithoutCrash() {
        val now = Timestamp.now()
        val adminDoc = mapOf<String, Any?>(
            "id" to "notif_admin_001",
            "userId" to "recipient_uid",
            "title" to "Official Bondly Announcement",
            "message" to "Welcome to the new Bondly update!",
            "type" to "admin_announcement",
            "targetId" to "admin_announcement",
            "senderName" to "Bondly Official",
            "senderPhotoUrl" to "",
            "read" to false,
            "delivered" to false,
            "deliveryStatus" to "queued",
            "pushDispatched" to true,
            "createdAt" to now
        )

        val parsed = CustomClassMapper.convertToCustomClass(adminDoc, NotificationItem::class.java, null)
        assertNotNull(parsed)
        assertEquals("notif_admin_001", parsed.id)
        assertEquals("admin_announcement", parsed.type)
        assertEquals("Official Bondly Announcement", parsed.title)
        assertEquals("Welcome to the new Bondly update!", parsed.body)
        assertEquals("", parsed.actionStatus)
        assertFalse(parsed.isRead)
        assertFalse(parsed.isDelivered)
    }

    @Test
    fun adminBroadcastNotification_withNullAndMissingFields_parsesSafely() {
        val broadcastDoc = mapOf<String, Any?>(
            "id" to null,
            "userId" to "recipient_uid",
            "title" to "Scheduled Maintenance",
            "body" to "Bondly will undergo brief maintenance tonight.",
            "type" to "admin_announcement",
            "targetId" to null,
            "senderName" to null,
            "senderPhotoUrl" to null,
            "actionStatus" to null,
            "isRead" to false,
            "isDelivered" to null,
            "deliveryStatus" to "queued",
            "timestamp" to 1715000000L // legacy epoch seconds
        )

        val parsed = NotificationParser.fromMap("broadcast_doc_7", broadcastDoc)
        assertEquals("broadcast_doc_7", parsed.id)
        assertEquals("Scheduled Maintenance", parsed.title)
        assertEquals("Bondly will undergo brief maintenance tonight.", parsed.message)
        assertEquals("admin_announcement", parsed.type)
        assertEquals("", parsed.targetId)
        assertEquals("", parsed.senderName)
        assertEquals("", parsed.actionStatus)
        assertFalse(parsed.isRead)
        assertFalse(parsed.isDelivered)
        assertEquals(1715000000L, parsed.createdAt?.seconds)
    }

    @Test
    fun malformedNotification_withUnexpectedTypeAndInvalidTimestamp_neverCrashes() {
        val malformed = mapOf<String, Any?>(
            "title" to null,
            "message" to null,
            "type" to "unknown_future_type",
            "read" to "false",
            "delivered" to "0",
            "createdAt" to "not-a-timestamp"
        )

        val parsed = NotificationParser.fromMap("malformed_doc_1", malformed)
        assertEquals("malformed_doc_1", parsed.id)
        assertEquals("unknown_future_type", parsed.type)
        assertEquals("", parsed.title)
        assertEquals("", parsed.message)
        assertFalse(parsed.read)
        assertFalse(parsed.isDelivered)
        assertNull(parsed.createdAt)
    }

    // -------------------------------------------------------------------------
    // 3. System Tray Notification Posting & Channel Alignment Tests
    // -------------------------------------------------------------------------

    @Test
    fun systemNotification_postsUserRequestAndAdminAnnouncementWithoutCrash() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        BondlyNotificationManager.createNotificationChannels(context)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channelIds = nm.notificationChannels.map { it.id }.toSet()
            assertTrue(channelIds.contains(BondlyNotificationManager.CHANNEL_CALLS))
            assertTrue(channelIds.contains(BondlyNotificationManager.CHANNEL_MISSED_CALLS))
            assertTrue(channelIds.contains(BondlyNotificationManager.CHANNEL_MATCHES))
            assertTrue(channelIds.contains(BondlyNotificationManager.CHANNEL_MESSAGES))
            assertTrue(channelIds.contains(BondlyNotificationManager.CHANNEL_ANNOUNCEMENTS))
            assertTrue(channelIds.contains(BondlyNotificationManager.CHANNEL_GENERAL))
        }

        // User-to-user match request notification
        BondlyNotificationManager.showSystemNotification(
            context = context,
            title = "New Match Request",
            message = "Aarav sent you a match request.",
            type = "match_request",
            targetId = "sender_uid",
            senderName = "Aarav",
            notificationIdKey = "notif_req_1"
        )

        // Admin-to-user notification (including blank fallback test)
        BondlyNotificationManager.showSystemNotification(
            context = context,
            title = "Official Bondly Announcement",
            message = "Community safety reminder from Bondly.",
            type = "admin_announcement",
            targetId = "admin_announcement",
            senderName = "Bondly Official",
            notificationIdKey = "notif_admin_1"
        )

        BondlyNotificationManager.showSystemNotification(
            context = context,
            title = "Missed Voice Call",
            message = "You missed a voice call from Aarav.",
            type = "missed_call",
            targetId = "call_missed_1",
            senderName = "Aarav",
            notificationIdKey = "missed_call_call_missed_1"
        )

        BondlyNotificationManager.showSystemNotification(
            context = context,
            title = "",
            message = "",
            type = "unexpected_type",
            targetId = "",
            senderName = "",
            notificationIdKey = "notif_blank_1"
        )

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val shadowNm = Shadows.shadowOf(nm)
        assertTrue(
            "Expected all 4 distinct notifications to be posted without colliding or crashing",
            shadowNm.allNotifications.size >= 4
        )
    }

    // -------------------------------------------------------------------------
    // 4. All Firestore Models with @get:Exclude Deserialize Cleanly
    // -------------------------------------------------------------------------

    @Test
    fun allFirestoreModels_haveNoConflictingGettersInCustomClassMapper() {
        val profile = CustomClassMapper.convertToCustomClass(
            mapOf("userId" to "u1", "displayName" to "Aarav", "role" to "user"),
            UserProfile::class.java,
            null
        )
        assertEquals("u1", profile.userId)

        val call = CustomClassMapper.convertToCustomClass(
            mapOf("callId" to "c1", "callerUid" to "u1", "receiverUid" to "u2", "status" to "ringing"),
            CallSession::class.java,
            null
        )
        assertEquals("c1", call.callId)

        val report = CustomClassMapper.convertToCustomClass(
            mapOf("id" to "r1", "reporterUid" to "u1", "reportedUid" to "u2", "status" to "pending"),
            Report::class.java,
            null
        )
        assertEquals("r1", report.reportId)

        val index = CustomClassMapper.convertToCustomClass(
            mapOf("userId" to "u1", "memberId" to "BD123456", "displayName" to "Aarav"),
            PublicUserIndex::class.java,
            null
        )
        assertEquals("BD123456", index.displayMemberId)
    }
}
