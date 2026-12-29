package com.example

import com.example.data.model.Match
import com.example.data.model.MemberSearchResult
import com.example.data.model.UserProfile
import com.example.data.model.UserProfileParser
import com.example.data.repository.BondlyRepository
import com.example.ui.Screen
import com.example.ui.viewmodel.BondlySessionUiViewModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProfileNavigationRegressionTest {

    @Test
    fun shouldUsePublicProfileStream_alwaysTrueForOtherMembersAndFalseForSelfOrBlank() {
        assertTrue(BondlyRepository.shouldUsePublicProfileStream("firebase_uid_target", "firebase_uid_viewer"))
        assertTrue(BondlyRepository.shouldUsePublicProfileStream("BD418671", "firebase_uid_viewer"))
        assertFalse(BondlyRepository.shouldUsePublicProfileStream("firebase_uid_viewer", "firebase_uid_viewer"))
        assertFalse(BondlyRepository.shouldUsePublicProfileStream("  firebase_uid_viewer  ", "firebase_uid_viewer"))
        assertFalse(BondlyRepository.shouldUsePublicProfileStream("", "firebase_uid_viewer"))
        assertFalse(BondlyRepository.shouldUsePublicProfileStream("   ", "firebase_uid_viewer"))
    }

    @Test
    fun isLikelyMemberId_detectsMemberIdsAndRejectsFirebaseUids() {
        assertTrue(BondlyRepository.isLikelyMemberId("BD418671"))
        assertTrue(BondlyRepository.isLikelyMemberId("bd418671"))
        assertTrue(BondlyRepository.isLikelyMemberId(" BD979241 "))
        assertTrue(BondlyRepository.isLikelyMemberId("BD12345678"))
        assertFalse(BondlyRepository.isLikelyMemberId("abc123XYZdef456GHI789jkl012"))
        assertFalse(BondlyRepository.isLikelyMemberId(""))
        assertFalse(BondlyRepository.isLikelyMemberId(null))
    }

    @Test
    fun canonicalizeProfileUserId_overridesLegacyMismatchedOrMemberIdFieldWithDocUid() {
        val rawLegacyPublicDoc = mapOf<String, Any?>(
            "id" to "BD418671",
            "memberId" to "BD418671",
            "displayName" to "Aarav",
            "age" to 25,
            "city" to "Kolkata",
            "state" to "West Bengal",
            "bio" to "Music and travel",
            "interests" to listOf("Music", "Travel"),
            "profilePhotoUrls" to listOf("https://i.ibb.co/p1.jpg"),
            "profileCompleted" to true,
            "accountStatus" to "active"
        )
        val parsed = UserProfileParser.fromMap("firebase_uid_418671", rawLegacyPublicDoc)
        // Raw parser picked "id" ("BD418671") before canonicalization
        assertEquals("BD418671", parsed.userId)

        val canonical = BondlyRepository.canonicalizeProfileUserId(parsed, "firebase_uid_418671")
        assertEquals("firebase_uid_418671", canonical.userId)
        assertEquals("BD418671", canonical.effectiveMemberId)
        assertEquals("Aarav", canonical.displayName)
    }

    @Test
    fun canonicalizeProfileUserId_preservesMatchingUidAndHandlesBlankCanonicalUid() {
        val profile = UserProfile(userId = "uid_abc_123", memberId = "BD418671", displayName = "Riya")
        assertEquals(profile, BondlyRepository.canonicalizeProfileUserId(profile, "uid_abc_123"))
        assertEquals(profile, BondlyRepository.canonicalizeProfileUserId(profile, ""))
        assertEquals(profile, BondlyRepository.canonicalizeProfileUserId(profile, "   "))
    }

    @Test
    fun searchMemberResultToPublicProfileNavigation_preservesExactFirebaseUidAndBackstack() {
        val vm = BondlySessionUiViewModel()
        vm.bindSession("viewer_uid_001")
        vm.navigateTo(Screen.SearchById)

        val searchResult = MemberSearchResult(
            found = true,
            isSelf = false,
            profile = BondlyRepository.canonicalizeProfileUserId(
                UserProfile(
                    userId = "BD418671",
                    memberId = "BD418671",
                    publicUserId = "BD418671",
                    displayName = "Sneha",
                    age = 24
                ),
                canonicalUid = "target_firebase_uid_888"
            )
        )

        val targetUid = searchResult.profile!!.userId
        assertEquals("target_firebase_uid_888", targetUid)

        vm.navigateTo(Screen.PublicProfile(targetUid))
        val current = vm.currentScreen.value
        assertTrue(current is Screen.PublicProfile)
        assertEquals("target_firebase_uid_888", (current as Screen.PublicProfile).userId)

        // Navigating back returns to SearchById, then Main
        vm.navigateBack()
        assertEquals(Screen.SearchById, vm.currentScreen.value)
        vm.navigateBack()
        assertEquals(Screen.Main, vm.currentScreen.value)
    }

    @Test
    fun matchesAndChatNavigation_partnerIdResolvesExactFirebaseUid() {
        val match = Match(
            id = "uid_a_uid_b",
            user1Id = "uid_a",
            user2Id = "uid_b",
            user1MemberId = "BD111111",
            user2MemberId = "BD418671",
            users = listOf("uid_a", "uid_b")
        )
        assertEquals("uid_b", match.partnerId("uid_a"))
        assertEquals("uid_a", match.partnerId("uid_b"))

        val vm = BondlySessionUiViewModel()
        vm.bindSession("uid_a")
        vm.navigateTo(Screen.PublicProfile(match.partnerId("uid_a")))
        assertEquals(Screen.PublicProfile("uid_b"), vm.currentScreen.value)
    }
}
