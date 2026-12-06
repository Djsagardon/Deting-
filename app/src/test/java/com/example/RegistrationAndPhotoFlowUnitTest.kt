package com.example

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import com.example.data.model.DailyUsageQuota
import com.example.data.model.ProfileResolutionResult
import com.example.data.model.UserProfile
import com.example.data.model.UserProfileParser
import com.example.data.repository.BondlyRepository
import com.example.data.repository.ImageUploadRepository
import com.example.data.upload.PhotoSlotState
import com.example.data.upload.ProfilePhotoUploadManager
import com.example.ui.Screen
import com.example.ui.viewmodel.BondlySessionUiViewModel
import com.example.ui.viewmodel.OnboardingViewModel
import com.example.util.AsiaKolkataTime
import com.example.util.AuthExpiredException
import com.example.util.BondlyErrorClassifier
import com.example.util.DatabasePermissionException
import com.example.util.GenderDiscoveryPolicy
import com.example.util.MemberIdAllocationException
import com.example.util.NoInternetException
import com.example.util.ServerTimeoutException
import com.example.util.ServerUnavailableException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RegistrationAndPhotoFlowUnitTest {

    private fun testContext(): Context = RuntimeEnvironment.getApplication()

    @Test
    fun `photo picker empty selection preserves current slots and does not disrupt state`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val manager = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true },
            customUploader = { _, uri, _, slot -> Result.success("https://cdn.example.com/$slot/${uri.lastPathSegment}") }
        )

        val uri0 = Uri.parse("content://media/picker/photo0.jpg")
        manager.onSinglePhotoSelected(testContext(), 0, uri0, "uid_1")
        advanceUntilIdle()
        manager.awaitPendingUploads()
        assertEquals("Expected Success but slot0=${manager.slots.value[0]}", 1, manager.countSuccessful())

        // User opens picker and cancels (empty list)
        manager.onMultiplePhotosSelected(testContext(), emptyList(), "uid_1")
        advanceUntilIdle()

        assertEquals(1, manager.countSuccessful())
        assertTrue(manager.slots.value[0] is PhotoSlotState.Success)
        assertTrue(manager.slots.value[1] is PhotoSlotState.Empty)
    }

    @Test
    fun `non-blocking continue is ready as soon as 5 photos are selected while uploads run in background`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val uploadGate = CompletableDeferred<Unit>()
        val uploadCalls = AtomicInteger(0)

        val manager = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true },
            customUploader = { _, _, _, slot ->
                uploadCalls.incrementAndGet()
                uploadGate.await()
                Result.success("https://cdn.example.com/photo_$slot.jpg")
            }
        )

        val uris = (0..4).map { Uri.parse("content://media/picker/img_$it.jpg") }
        manager.onMultiplePhotosSelected(testContext(), uris, "uid_2")

        // Immediately after selecting 5 photos (before background uploads finish):
        // Step 3 Continue must be ready (countReadyOrInFlight == 5) and non-blocking!
        assertEquals(5, manager.countReadyOrInFlight())
        assertEquals(0, manager.countSuccessful())
        assertTrue(manager.hasPendingUploads())

        // Duplicate selection of the exact same 5 URIs must NOT trigger duplicate uploads
        manager.onMultiplePhotosSelected(testContext(), uris, "uid_2")

        // Release uploads and await completion (simulating Step 4 Finish awaiting background uploads)
        uploadGate.complete(Unit)
        advanceUntilIdle()

        assertTrue(manager.awaitPendingUploads())
        assertEquals(5, manager.countSuccessful())
        assertEquals(5, uploadCalls.get())
        assertEquals(5, manager.getSuccessfulUrls().size)
    }

    @Test
    fun `failed upload never marks slot successful and retry reuses cached remote URL on persist failure`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val imageUploads = AtomicInteger(0)
        val firestoreSaves = AtomicInteger(0)
        var shouldFailSave = true

        val manager = ProfilePhotoUploadManager(
            persistToProfileImmediately = true,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true },
            customUploader = { _, _, _, slot ->
                imageUploads.incrementAndGet()
                Result.success("https://cdn.example.com/cached_$slot.jpg")
            },
            customRemoteSlotPersister = { _, _, _ ->
                firestoreSaves.incrementAndGet()
                if (shouldFailSave) Result.failure(ServerUnavailableException()) else Result.success(Unit)
            }
        )

        manager.onSinglePhotoSelected(testContext(), 0, Uri.parse("content://media/picker/a.jpg"), "uid_3")
        advanceUntilIdle()
        manager.awaitPendingUploads()

        val failed = manager.slots.value[0]
        assertTrue("Expected Failed but slot0=$failed", failed is PhotoSlotState.Failed)
        assertEquals("https://cdn.example.com/cached_0.jpg", (failed as PhotoSlotState.Failed).cachedRemoteUrl)
        assertEquals(0, manager.countSuccessful())

        // Retry after server recovers — must reuse cachedRemoteUrl without re-uploading image!
        shouldFailSave = false
        manager.retrySlot(testContext(), 0, "uid_3")
        advanceUntilIdle()
        manager.awaitPendingUploads()

        assertEquals(1, imageUploads.get())
        assertEquals(2, firestoreSaves.get())
        assertTrue(manager.slots.value[0] is PhotoSlotState.Success)
        assertEquals("https://cdn.example.com/cached_0.jpg", (manager.slots.value[0] as PhotoSlotState.Success).remoteUrl)
    }

    @Test
    fun `clearSlot cancels stale upload overwrite and removes photo cleanly`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val gate = CompletableDeferred<Unit>()

        val manager = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true },
            customUploader = { _, _, _, _ ->
                gate.await()
                Result.success("https://cdn.example.com/stale.jpg")
            }
        )

        manager.onSinglePhotoSelected(testContext(), 0, Uri.parse("content://media/picker/stale.jpg"), "uid_4")
        // Advance just enough for upload to enter in-flight state
        delay(10)
        // User removes photo while it is still uploading
        manager.clearSlot(0, "uid_4")
        gate.complete(Unit)
        advanceUntilIdle()

        // Stale upload result must NOT overwrite the removed Empty state
        assertTrue(manager.slots.value[0] is PhotoSlotState.Empty)
        assertEquals(0, manager.countSuccessful())
    }

    @Test
    fun `OnboardingViewModel preserves step and entered fields when initialProfile updates mid-onboarding`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val vm = OnboardingViewModel()
        val manager = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true }
        )

        // New user starts with null initialProfile (AuthenticatedProfileNotCreated)
        vm.bindUserForTest("new_user_1", null, manager)
        assertEquals(1, vm.uiState.value.currentStep)

        // User fills Step 1 & Step 2 and reaches Step 3 (Photos)
        vm.updateFullName("Riya Sharma")
        vm.updateGender("Woman")
        vm.updateCity("Pune")
        vm.updateSelectedState("Maharashtra")
        vm.updateBio("Coffee lover and weekend hiker")
        vm.toggleHobby("Music")
        vm.toggleHobby("Travel")
        vm.toggleHobby("Coffee")
        vm.updateMobileNumber("9876543210")
        vm.setMobileConfirmed(true)
        vm.setCurrentStep(3)
        vm.setTargetSingleSlotIndex(2)

        // Simulate Firestore listener delivering a partial Incomplete profile update mid-onboarding
        val partialServerProfile = UserProfile(
            userId = "new_user_1",
            memberId = "BD556677",
            publicUserId = "BD556677",
            profileCompleted = false
        )
        vm.bindUserForTest("new_user_1", partialServerProfile, manager)

        // CRITICAL: Step 3, entered form fields, and picker slot index MUST remain intact!
        val state = vm.uiState.value
        assertEquals(3, state.currentStep)
        assertEquals("Riya Sharma", state.fullName)
        assertEquals("Woman", state.gender)
        assertEquals("9876543210", state.mobileNumber)
        assertTrue(state.isMobileConfirmed)
        assertEquals(2, state.targetSingleSlotIndex)
        // Server Member ID is safely merged without clobbering UI state
        assertEquals("BD556677", state.preservedMemberId)
    }

    @Test
    fun `Member ID candidate generator produces valid uppercase BD format and expands digits on dense retries`() {
        for (attempt in 0..5) {
            val id = BondlyRepository.generateMemberIdCandidate(attempt)
            assertTrue("Expected 6-digit BD ID, got $id", Regex("^BD[0-9]{6}$").matches(id))
            assertTrue(BondlyRepository.MEMBER_ID_REGEX.matches(id))
        }
        for (attempt in 6..8) {
            val id = BondlyRepository.generateMemberIdCandidate(attempt)
            assertTrue("Expected 7-digit BD ID, got $id", Regex("^BD[0-9]{7}$").matches(id))
            assertTrue(BondlyRepository.MEMBER_ID_REGEX.matches(id))
        }
        val id8 = BondlyRepository.generateMemberIdCandidate(9)
        assertTrue("Expected 8-digit BD ID, got $id8", Regex("^BD[0-9]{8}$").matches(id8))
        assertTrue(BondlyRepository.MEMBER_ID_REGEX.matches(id8))

        assertEquals("BD979241", BondlyRepository.normalizeMemberId("bd979241"))
        assertEquals("BD979241", BondlyRepository.normalizeMemberId("  BD979241 "))
        assertEquals("", BondlyRepository.normalizeMemberId("   "))
    }

    @Test
    fun `BondlyErrorClassifier distinguishes network, auth, permission, timeout, and Member ID allocation errors`() {
        val netMsg = BondlyErrorClassifier.getUserFriendlyMessage(NoInternetException())
        val authMsg = BondlyErrorClassifier.getUserFriendlyMessage(AuthExpiredException())
        val permMsg = BondlyErrorClassifier.getUserFriendlyMessage(
            DatabasePermissionException("Member ID registration was rejected by database security rules.")
        )
        val timeoutMsg = BondlyErrorClassifier.getUserFriendlyMessage(ServerTimeoutException())
        val allocMsg = BondlyErrorClassifier.getUserFriendlyMessage(MemberIdAllocationException())

        assertTrue(netMsg.contains("internet", ignoreCase = true))
        assertTrue(authMsg.contains("session", ignoreCase = true) || authMsg.contains("sign in", ignoreCase = true))
        assertTrue(permMsg.contains("security rules", ignoreCase = true))
        assertTrue(timeoutMsg.contains("timed out", ignoreCase = true))
        assertTrue(allocMsg.contains("Member ID", ignoreCase = true))
        assertNotEquals(permMsg, allocMsg)
        assertNotEquals(netMsg, allocMsg)
    }

    @Test
    fun `Part 1 core helpers enforce gender policy, IST date key, daily quotas, and existing profile evaluation`() {
        assertTrue(GenderDiscoveryPolicy.isEligibleDiscoverGender("Man", "Woman"))
        assertTrue(GenderDiscoveryPolicy.isEligibleDiscoverGender("female", "male"))
        assertFalse(GenderDiscoveryPolicy.isEligibleDiscoverGender("Man", "Man"))
        assertFalse(GenderDiscoveryPolicy.isEligibleDiscoverGender("Woman", "Woman"))

        val dateKey = AsiaKolkataTime.todayDateKey(1777660199_000L) // 2026-05-01T18:29:59Z -> 2026-05-01 IST
        assertEquals("2026-05-01", dateKey)

        val quota = DailyUsageQuota(
            messagesSent = 19,
            dailyMessageLimit = 20,
            connectedCallsCount = 1,
            dailyCallLimit = 1
        )
        assertEquals(1, quota.remainingMessages)
        assertEquals(0, quota.remainingCalls)

        val existingUser = UserProfile(
            userId = "u_existing",
            memberId = "BD979241",
            publicUserId = "BD979241",
            displayName = "Aarav",
            gender = "Man",
            age = 26,
            profilePhotoUrls = listOf("u1", "u2", "u3", "u4", "u5"),
            rulesAccepted = true,
            profileCompleted = true
        )
        assertTrue(UserProfileParser.evaluateProfile(existingUser) is ProfileResolutionResult.Completed)
    }

    @Test
    fun `selecting 5 photos one by one preserves earlier slots and never triggers duplicate uploads`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val uploadCalls = AtomicInteger(0)

        val manager = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true },
            customUploader = { _, _, _, slot ->
                uploadCalls.incrementAndGet()
                Result.success("https://cdn.example.com/single_$slot.jpg")
            }
        )

        for (slot in 0 until 5) {
            manager.onSinglePhotoSelected(testContext(), slot, Uri.parse("content://media/picker/one_$slot.jpg"), "uid_one")
        }
        // Re-selecting slot 2 with the exact same URI must be deduplicated
        manager.onSinglePhotoSelected(testContext(), 2, Uri.parse("content://media/picker/one_2.jpg"), "uid_one")

        advanceUntilIdle()
        assertTrue(manager.awaitPendingUploads())
        assertEquals(5, manager.countSuccessful())
        assertEquals(5, uploadCalls.get())
        assertEquals(5, manager.countSelectedOrActive())
    }

    @Test
    fun `SavedStateHandle restores OnboardingViewModel step, form fields, and target slot across process recreation`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val sharedHandle = SavedStateHandle()
        val manager1 = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true }
        )

        val vmBeforeKill = OnboardingViewModel(sharedHandle)
        vmBeforeKill.bindUserForTest("uid_restore", null, manager1)
        vmBeforeKill.updateFullName("Ananya Roy")
        vmBeforeKill.updateGender("Woman")
        vmBeforeKill.updateCity("Kolkata")
        vmBeforeKill.updateSelectedState("West Bengal")
        vmBeforeKill.setCurrentStep(3)
        vmBeforeKill.setTargetSingleSlotIndex(2)

        // Simulate OS killing the app process while the system Photo Picker is open,
        // then recreating OnboardingViewModel with the same SavedStateHandle
        val manager2 = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true }
        )
        val vmAfterRecreate = OnboardingViewModel(sharedHandle)
        vmAfterRecreate.bindUserForTest("uid_restore", null, manager2)

        val restored = vmAfterRecreate.uiState.value
        assertEquals(3, restored.currentStep)
        assertEquals("Ananya Roy", restored.fullName)
        assertEquals("Woman", restored.gender)
        assertEquals("Kolkata", restored.city)
        assertEquals("West Bengal", restored.selectedState)
        assertEquals(2, vmAfterRecreate.consumeTargetSingleSlotIndex())
    }

    @Test
    fun `BondlySessionUiViewModel preserves PhotoManagementScreen and target slot across picker recreation`() {
        val sharedHandle = SavedStateHandle()
        val vm1 = BondlySessionUiViewModel(sharedHandle)
        vm1.bindSession("uid_session")
        vm1.navigateTo(Screen.PhotoManagement)
        vm1.targetSinglePhotoSlotIndex = 4

        val vm2 = BondlySessionUiViewModel(sharedHandle)
        vm2.bindSession("uid_session")
        assertEquals(Screen.PhotoManagement, vm2.currentScreen.value)
        assertEquals(4, vm2.targetSinglePhotoSlotIndex)
    }

    @Test
    fun `ImageUploadRepository parses valid ImgBB URLs and never exposes internal server key wording`() {
        val okJson = """{"success":true,"status":200,"data":{"url":"https://i.ibb.co/abc/profile.jpg"}}"""
        val parsed = ImageUploadRepository.parseImgbbResponse(okJson, 0)
        assertTrue(parsed.isSuccess)
        assertEquals("https://i.ibb.co/abc/profile.jpg", parsed.getOrNull())

        val badJson = """{"success":false,"error":{"message":"Invalid image"}}"""
        val failed = ImageUploadRepository.parseImgbbResponse(badJson, 0)
        assertTrue(failed.isFailure)
        val errText = failed.exceptionOrNull()?.message.orEmpty()
        assertFalse(errText.contains("server key", ignoreCase = true))
        assertFalse(errText.contains("Upload Server", ignoreCase = true))
    }
}
