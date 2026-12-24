package com.example

import com.example.data.model.Match
import com.example.data.model.NotificationItem
import com.example.data.model.NotificationParser
import com.example.data.model.UserProfile
import com.example.data.model.UserProfileParser
import com.example.data.repository.BondlyRepository
import com.example.ui.viewmodel.OnboardingUiState
import com.example.util.DobValidationResult
import com.example.util.DobValidator
import com.example.util.ForegroundNotificationPolicy
import com.example.util.NotificationExpirationPolicy
import com.google.firebase.Timestamp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.Date

/**
 * Comprehensive regression tests covering all 4 Bondly production updates (TEST A through TEST J):
 * - Update 1: Mutual Matches visibility, symmetry for both users, legacy compatibility & deduplication
 * - Update 2: One-time automatic Welcome notification for brand-new accounts
 * - Update 3: Blank MM / DD / YYYY Date of Birth input with strict calendar & 18+ age validation
 * - Update 4: 48-hour notification expiration excluding successful match notifications & pending requests
 */
class FourUpdatesRegressionTest {

    // =========================================================================
    // UPDATE 1: MATCHES SYMMETRY, DEDUPLICATION & LEGACY COMPATIBILITY
    // =========================================================================

    @Test
    fun testA_MatchPartnerHelpersResolveOtherUserForBothParticipants() {
        val match = Match(
            id = "uidA_uidB",
            user1Id = "uidA",
            user2Id = "uidB",
            user1Name = "Aarav",
            user2Name = "Meera",
            user1Photo = "https://img/a.jpg",
            user2Photo = "https://img/b.jpg",
            user1MemberId = "BD100001",
            user2MemberId = "BD200002",
            users = listOf("uidA", "uidB")
        )

        // From User A's perspective -> sees User B
        assertEquals("uidB", match.partnerId("uidA"))
        assertEquals("Meera", match.partnerName("uidA"))
        assertEquals("https://img/b.jpg", match.partnerPhoto("uidA"))
        assertEquals("BD200002", match.partnerMemberId("uidA"))

        // From User B's perspective -> sees User A
        assertEquals("uidA", match.partnerId("uidB"))
        assertEquals("Aarav", match.partnerName("uidB"))
        assertEquals("https://img/a.jpg", match.partnerPhoto("uidB"))
        assertEquals("BD100001", match.partnerMemberId("uidB"))
    }

    @Test
    fun testB_MergeAndDeduplicateMatchesCombinesModernAndLegacyWithoutDuplicates() {
        val t1 = Timestamp(Date(1_700_000_000_000L))
        val t2 = Timestamp(Date(1_700_000_500_000L))

        val canonicalMatch = Match(
            id = "uidA_uidB",
            user1Id = "uidA",
            user2Id = "uidB",
            user1Name = "Aarav",
            user2Name = "Meera",
            user1MemberId = "BD100001",
            user2MemberId = "BD200002",
            users = listOf("uidA", "uidB"),
            createdAt = t1
        )
        val duplicateLegacyMatch = Match(
            id = "legacy_random_doc_id",
            user1Id = "uidA",
            user2Id = "uidB",
            user1Name = "Aarav",
            user2Name = "Meera",
            users = emptyList(),
            createdAt = t2
        )
        val legacyOnlyMatch = Match(
            id = "legacy_pair_ac",
            user1Id = "uidC",
            user2Id = "uidA",
            user1Name = "Kabir",
            user2Name = "Aarav",
            users = emptyList(),
            createdAt = t2
        )
        val blockedMatch = Match(
            id = "uidA_uidBlocked",
            user1Id = "uidA",
            user2Id = "uidBlocked",
            users = listOf("uidA", "uidBlocked"),
            createdAt = t2
        )

        val mergedForA = BondlyRepository.mergeAndDeduplicateMatches(
            myUid = "uidA",
            sources = listOf(
                listOf(canonicalMatch, blockedMatch),
                listOf(duplicateLegacyMatch),
                listOf(legacyOnlyMatch)
            ),
            blockedUids = setOf("uidBlocked")
        )

        assertEquals(2, mergedForA.size)
        // Most recent (uidC) first, canonical doc preferred over duplicate legacy doc for uidA_uidB
        assertEquals("legacy_pair_ac", mergedForA[0].id)
        assertEquals("uidA_uidB", mergedForA[1].id)

        // Symmetric check for User B
        val mergedForB = BondlyRepository.mergeAndDeduplicateMatches(
            myUid = "uidB",
            sources = listOf(listOf(canonicalMatch), emptyList(), listOf(duplicateLegacyMatch)),
            blockedUids = emptySet()
        )
        assertEquals(1, mergedForB.size)
        assertEquals("uidA_uidB", mergedForB[0].id)
        assertEquals("uidA", mergedForB[0].partnerId("uidB"))
    }

    // =========================================================================
    // UPDATE 2: ONE-TIME AUTOMATIC WELCOME NOTIFICATION
    // =========================================================================

    @Test
    fun testD_WelcomeNotificationDeterministicIdAndExactCopy() {
        assertEquals("welcome_user123", NotificationExpirationPolicy.welcomeNotificationId("user123"))
        assertEquals("Welcome to Mini Match!", NotificationExpirationPolicy.WELCOME_TITLE)
        assertEquals(
            "Welcome to Mini Match! Your journey starts here. Complete your profile and discover new connections.",
            NotificationExpirationPolicy.WELCOME_MESSAGE
        )
        assertEquals("welcome", NotificationExpirationPolicy.WELCOME_TYPE)
    }

    @Test
    fun testE_UserProfileParserPreservesWelcomeNotificationSentFlag() {
        val existingUserMap = mapOf<String, Any?>(
            "userId" to "uid_existing",
            "memberId" to "BD555555",
            "displayName" to "Priya",
            "profileCompleted" to true,
            "welcomeNotificationSent" to true,
            "profilePhotoUrls" to listOf("p1", "p2", "p3", "p4", "p5")
        )
        val parsed = UserProfileParser.fromMap("uid_existing", existingUserMap)
        assertTrue(parsed.welcomeNotificationSent)

        val brandNewMap = mapOf<String, Any?>(
            "userId" to "uid_new",
            "displayName" to "Rohan"
        )
        val parsedNew = UserProfileParser.fromMap("uid_new", brandNewMap)
        assertFalse(parsedNew.welcomeNotificationSent)
    }

    // =========================================================================
    // UPDATE 3: DATE OF BIRTH BLANK DEFAULT & STRICT DD / MM / YYYY VALIDATION
    // =========================================================================

    @Test
    fun testF_OnboardingUiStateStartsCompletelyBlankForDob() {
        val state = OnboardingUiState()
        assertEquals("", state.birthDay)
        assertEquals("", state.birthMonth)
        assertEquals("", state.birthYear)
    }

    @Test
    fun testF_DobValidatorRejectsBlankImpossibleFutureAndUnderageDates() {
        val fixedToday = Calendar.getInstance().apply {
            clear()
            set(2026, Calendar.MAY, 15) // May 15, 2026
        }

        // Blank
        assertTrue(DobValidator.validate("", "", "", fixedToday) is DobValidationResult.Invalid)
        assertTrue(DobValidator.validate("", "05", "2000", fixedToday) is DobValidationResult.Invalid)

        // Invalid day / month (DD / MM / YYYY order)
        assertTrue(DobValidator.validate("10", "13", "1998", fixedToday) is DobValidationResult.Invalid)
        assertTrue(DobValidator.validate("00", "05", "1998", fixedToday) is DobValidationResult.Invalid)
        assertTrue(DobValidator.validate("10", "00", "1998", fixedToday) is DobValidationResult.Invalid)

        // Impossible calendar dates (Feb 30, Apr 31, non-leap Feb 29)
        assertTrue(DobValidator.validate("30", "02", "1999", fixedToday) is DobValidationResult.Invalid)
        assertTrue(DobValidator.validate("31", "04", "2000", fixedToday) is DobValidationResult.Invalid)
        assertTrue(DobValidator.validate("29", "02", "2001", fixedToday) is DobValidationResult.Invalid)

        // Future date (16 / 05 / 2026 when today is 15 / 05 / 2026)
        assertTrue(DobValidator.validate("16", "05", "2026", fixedToday) is DobValidationResult.Invalid)
        assertTrue(DobValidator.validate("01", "01", "2030", fixedToday) is DobValidationResult.Invalid)

        // Underage by 1 day (16 / 05 / 2008 is 17 on 15 / 05 / 2026)
        val underage = DobValidator.validate("16", "05", "2008", fixedToday)
        assertTrue(underage is DobValidationResult.Invalid)
        assertTrue((underage as DobValidationResult.Invalid).errorMessage.contains("18"))

        // Exactly 18 today (15 / 05 / 2008 on 15 / 05 / 2026)
        val exact18 = DobValidator.validate("15", "05", "2008", fixedToday)
        assertTrue(exact18 is DobValidationResult.Valid)
        assertEquals(18, (exact18 as DobValidationResult.Valid).parsed.age)
        assertEquals("2008-05-15", exact18.parsed.toStorageString())
        assertEquals("15 / 05 / 2008", exact18.parsed.toDisplayString())

        // Valid leap year (29 / 02 / 2000)
        val leapValid = DobValidator.validate("29", "02", "2000", fixedToday)
        assertTrue(leapValid is DobValidationResult.Valid)
        assertEquals(26, (leapValid as DobValidationResult.Valid).parsed.age)
        assertEquals("2000-02-29", leapValid.parsed.toStorageString())
        assertEquals("29 / 02 / 2000", leapValid.parsed.toDisplayString())
    }

    @Test
    fun testF_DobStoredFormatBackwardCompatibilityAndNoDefaultFabrication() {
        // Canonical ISO YYYY-MM-DD -> (day, month, year)
        assertEquals(Triple("24", "08", "1997"), DobValidator.parseStoredDobToDmyStrings("1997-08-24"))
        // Legacy Bondly DD/MM/YYYY -> (day, month, year)
        assertEquals(Triple("24", "08", "1997"), DobValidator.parseStoredDobToDmyStrings("24/08/1997"))
        // Blank stays blank (never fabricates 01/01/2000 or 15/08/2000)
        assertEquals(Triple("", "", ""), DobValidator.parseStoredDobToDmyStrings(""))
        assertEquals(Triple("", "", ""), DobValidator.parseStoredDobToDmyStrings(null))
    }

    // =========================================================================
    // UPDATE 4: 48-HOUR NOTIFICATION EXPIRATION & MATCH / PENDING EXCLUSIONS
    // =========================================================================

    @Test
    fun testG_OrdinaryNotificationsExpireExactlyAt48Hours() {
        val createdMs = 1_700_000_000_000L
        val at47h59m = createdMs + NotificationExpirationPolicy.EXPIRATION_DURATION_MS - 60_000L
        val at48h00m = createdMs + NotificationExpirationPolicy.EXPIRATION_DURATION_MS

        val ordinaryTypes = listOf("welcome", "system", "admin_announcement", "safety", "chat", "call", "match_rejected")
        for (type in ordinaryTypes) {
            val expiresAt = NotificationExpirationPolicy.computeExpiresAt(type, createdAtMillis = createdMs)
            assertNotNull("Type $type must have expiresAt", expiresAt)

            val item = NotificationItem(
                id = "notif_$type",
                userId = "uid1",
                title = "Test",
                message = "Body",
                type = type,
                neverExpires = false,
                createdAt = Timestamp(Date(createdMs)),
                expiresAt = expiresAt
            )
            assertFalse("$type should be visible before 48h", NotificationExpirationPolicy.isExpired(item, at47h59m))
            assertTrue("$type should expire at 48h", NotificationExpirationPolicy.isExpired(item, at48h00m))
            assertTrue("$type should be eligible for cleanup at 48h", NotificationExpirationPolicy.shouldAutoCleanup(item, at48h00m))
        }

        // Legacy notification without expiresAt falls back to createdAt + 48h
        val legacySystem = NotificationItem(
            id = "legacy_sys",
            userId = "uid1",
            title = "Old Notice",
            message = "Legacy",
            type = "system",
            createdAt = Timestamp(Date(createdMs)),
            expiresAt = null
        )
        assertFalse(NotificationExpirationPolicy.isExpired(legacySystem, at47h59m))
        assertTrue(NotificationExpirationPolicy.isExpired(legacySystem, at48h00m))
    }

    @Test
    fun testH_MatchNotificationsNeverExpireEvenAfterMonths() {
        val createdMs = 1_700_000_000_000L
        val after90Days = createdMs + (90L * 24L * 60L * 60L * 1000L)

        for (matchType in listOf("match", "match_accepted")) {
            assertNull("$matchType must NOT have expiresAt", NotificationExpirationPolicy.computeExpiresAt(matchType, createdAtMillis = createdMs))

            val matchNotif = NotificationItem(
                id = "notif_$matchType",
                userId = "uid1",
                title = "New Match!",
                message = "You matched!",
                type = matchType,
                neverExpires = true,
                createdAt = Timestamp(Date(createdMs)),
                expiresAt = null
            )
            assertFalse(NotificationExpirationPolicy.isExpired(matchNotif, after90Days))
            assertFalse(NotificationExpirationPolicy.shouldAutoCleanup(matchNotif, after90Days))

            // Even a legacy match notification with neverExpires=false or accidental expiresAt is strictly protected!
            val legacyMatchNotif = matchNotif.copy(
                neverExpires = false,
                expiresAt = Timestamp(Date(createdMs + 1000L))
            )
            assertFalse(NotificationExpirationPolicy.isExpired(legacyMatchNotif, after90Days))
            assertFalse(NotificationExpirationPolicy.shouldAutoCleanup(legacyMatchNotif, after90Days))
        }

        // NotificationParser defaults neverExpires = true for match_accepted even on legacy docs
        val parsedLegacyMatch = NotificationParser.fromMap(
            "m_notif",
            mapOf("userId" to "uid1", "type" to "match_accepted", "title" to "Match!", "message" to "Matched!")
        )
        assertTrue(parsedLegacyMatch.neverExpires)
    }

    @Test
    fun testI_PendingMatchRequestsNeverAutoExpireWhileResolvedOnesExpireAfter48h() {
        val createdMs = 1_700_000_000_000L
        val after10Days = createdMs + (10L * 24L * 60L * 60L * 1000L)

        assertNull(NotificationExpirationPolicy.computeExpiresAt("match_request", actionStatus = "pending", createdAtMillis = createdMs))

        val pendingReq = NotificationItem(
            id = "req_pending",
            userId = "uidB",
            title = "New Match Request",
            message = "Alice sent you a match request.",
            type = "match_request",
            actionStatus = "pending",
            createdAt = Timestamp(Date(createdMs))
        )
        assertFalse(NotificationExpirationPolicy.isExpired(pendingReq, after10Days))
        assertFalse(NotificationExpirationPolicy.shouldAutoCleanup(pendingReq, after10Days))

        val rejectedReq = pendingReq.copy(id = "req_rejected", actionStatus = "rejected")
        assertTrue(NotificationExpirationPolicy.isExpired(rejectedReq, after10Days))
        assertTrue(NotificationExpirationPolicy.shouldAutoCleanup(rejectedReq, after10Days))
    }

    // =========================================================================
    // FOREGROUND / BACKGROUND NOTIFICATION SUPPRESSION POLICY
    // =========================================================================

    @Test
    fun testJ_ForegroundNotificationPolicySuppressesInForegroundAndPostsInBackground() {
        val ordinaryTypes = listOf("chat", "match_request", "match_accepted", "admin_announcement", "welcome")
        for (type in ordinaryTypes) {
            assertFalse(
                "Ordinary type $type must NOT post tray notification while app is foreground",
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = true,
                    type = type,
                    targetId = "target_1"
                )
            )
            assertTrue(
                "Ordinary type $type must post tray notification while app is background",
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = false,
                    type = type,
                    targetId = "target_1"
                )
            )
        }

        // call_cancel never posts a tray notification
        assertFalse(
            ForegroundNotificationPolicy.shouldPostSystemNotification(
                isAppInForeground = false,
                type = "call_cancel",
                targetId = "call_123"
            )
        )
        assertFalse(
            ForegroundNotificationPolicy.shouldPostSystemNotification(
                isAppInForeground = true,
                type = "call_cancel",
                targetId = "call_123"
            )
        )

        // Incoming voice/video calls post in background, but suppress in foreground / active CallScreen
        for (callType in listOf("voice_call", "video_call")) {
            assertTrue(
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = false,
                    type = callType,
                    targetId = "call_123",
                    isOnCallScreen = false
                )
            )
            assertFalse(
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = true,
                    type = callType,
                    targetId = "call_123",
                    isOnCallScreen = true,
                    activeCallId = "call_123"
                )
            )
            assertFalse(
                ForegroundNotificationPolicy.shouldPostSystemNotification(
                    isAppInForeground = true,
                    type = callType,
                    targetId = "call_123",
                    isOnCallScreen = false
                )
            )
        }
    }
}
