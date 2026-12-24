package com.example

import com.example.data.model.UserProfile
import com.example.data.model.UserProfileParser
import com.example.util.AppLinksConfig
import com.example.util.ShareMessageFormatter
import com.example.verification.FaceGeometryDescriptor
import com.example.verification.FaceGeometryMatcher
import com.example.verification.FaceIssueCategory
import com.example.verification.FaceVerificationStatus
import com.example.verification.FrameQualityAnalyzer
import com.example.verification.LivenessChallengeTracker
import com.example.verification.LivenessFrameInput
import com.example.verification.LivenessStage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MajorUpdateUnitTest {

    private fun sampleDescriptor(
        aspect: Float = 0.78f,
        eyeSpan: Float = 0.44f,
        eyeToNose: Float = 0.28f,
        noseToMouth: Float = 0.16f,
        mouthWidth: Float = 0.85f,
        leftEyeMouth: Float = 1.25f,
        rightEyeMouth: Float = 1.25f,
        cheekSpan: Float = 0.62f
    ) = FaceGeometryDescriptor(
        faceAspectRatio = aspect,
        eyeSpanOverWidth = eyeSpan,
        eyeToNoseOverHeight = eyeToNose,
        noseToMouthOverHeight = noseToMouth,
        mouthWidthOverEyeSpan = mouthWidth,
        leftEyeToMouthOverEyeSpan = leftEyeMouth,
        rightEyeToMouthOverEyeSpan = rightEyeMouth,
        cheekSpanOverHeight = cheekSpan
    )

    @Test
    fun faceVerificationStatus_stepSatisfaction() {
        assertFalse(FaceVerificationStatus.isStepSatisfied(FaceVerificationStatus.NOT_STARTED))
        assertFalse(FaceVerificationStatus.isStepSatisfied(FaceVerificationStatus.CONSENT_GIVEN))
        assertFalse(FaceVerificationStatus.isStepSatisfied(FaceVerificationStatus.FAILED_RETRYABLE))
        assertTrue(FaceVerificationStatus.isStepSatisfied(FaceVerificationStatus.SELFIE_CHECKED_CLIENT))
        assertTrue(FaceVerificationStatus.isStepSatisfied(FaceVerificationStatus.MANUAL_REVIEW_REQUESTED))
        assertTrue(FaceVerificationStatus.isStepSatisfied(FaceVerificationStatus.VERIFIED))
    }

    @Test
    fun faceGeometryMatcher_matchingAndMismatchingCases() {
        val selfie = sampleDescriptor()
        val matchingRefs = listOf(
            sampleDescriptor(aspect = 0.79f, eyeSpan = 0.45f),
            sampleDescriptor(aspect = 0.77f, mouthWidth = 0.87f),
            sampleDescriptor(aspect = 0.80f, eyeToNose = 0.27f)
        )
        val passResult = FaceGeometryMatcher.evaluateAgainstReferences(
            selfie = selfie,
            references = matchingRefs,
            totalPhotosChecked = 5,
            downloadFailures = 0
        )
        assertTrue(passResult.passed)
        assertEquals(3, passResult.matchedPhotosCount)

        val mismatchRefs = listOf(
            sampleDescriptor(aspect = 1.30f, eyeSpan = 0.22f, eyeToNose = 0.55f, noseToMouth = 0.42f, mouthWidth = 1.50f),
            sampleDescriptor(aspect = 1.25f, eyeSpan = 0.20f, eyeToNose = 0.52f, noseToMouth = 0.40f, mouthWidth = 1.48f),
            sampleDescriptor(aspect = 1.28f, eyeSpan = 0.21f, eyeToNose = 0.54f, noseToMouth = 0.41f, mouthWidth = 1.52f)
        )
        val failResult = FaceGeometryMatcher.evaluateAgainstReferences(
            selfie = selfie,
            references = mismatchRefs,
            totalPhotosChecked = 5,
            downloadFailures = 0
        )
        assertFalse(failResult.passed)
        assertEquals(FaceIssueCategory.FACE_MISMATCH, failResult.issueCategory)
    }

    @Test
    fun faceGeometryMatcher_insufficientReferencesAndNetworkFailure() {
        val selfie = sampleDescriptor()
        val networkErr = FaceGeometryMatcher.evaluateAgainstReferences(
            selfie = selfie,
            references = listOf(sampleDescriptor()),
            totalPhotosChecked = 5,
            downloadFailures = 4
        )
        assertFalse(networkErr.passed)
        assertEquals(FaceIssueCategory.NETWORK_ERROR, networkErr.issueCategory)

        val noFaceErr = FaceGeometryMatcher.evaluateAgainstReferences(
            selfie = selfie,
            references = emptyList(),
            totalPhotosChecked = 5,
            downloadFailures = 0
        )
        assertFalse(noFaceErr.passed)
        assertEquals(FaceIssueCategory.INSUFFICIENT_REFERENCE_FACES, noFaceErr.issueCategory)
    }

    @Test
    fun livenessChallengeTracker_fullChallengeToAutoCapture() {
        val tracker = LivenessChallengeTracker()
        fun frame(
            ts: Long,
            faceCount: Int = 1,
            yaw: Float = 0f,
            leftEye: Float = 0.9f,
            rightEye: Float = 0.9f,
            brightness: Float = 130f,
            sharpness: Float = 30f
        ) = LivenessFrameInput(
            faceCount = faceCount,
            centerXNorm = 0.5f,
            centerYNorm = 0.5f,
            faceWidthNorm = 0.5f,
            yawDegrees = yaw,
            rollDegrees = 0f,
            leftEyeOpenProb = leftEye,
            rightEyeOpenProb = rightEye,
            brightness = brightness,
            sharpnessScore = sharpness,
            timestampMs = ts
        )

        // Error checks
        assertEquals(FaceIssueCategory.POOR_LIGHTING_DARK, tracker.processFrame(frame(100, brightness = 20f)).issue)
        assertEquals(FaceIssueCategory.MULTIPLE_FACES, tracker.processFrame(frame(200, faceCount = 2)).issue)
        assertEquals(FaceIssueCategory.BLURRY_IMAGE, tracker.processFrame(frame(300, sharpness = 5f)).issue)

        // Position -> Blink challenge
        assertEquals(LivenessStage.BLINK_CHALLENGE, tracker.processFrame(frame(1000)).stage)
        // Eyes open -> eyes closed -> eyes open completes blink
        tracker.processFrame(frame(1100, leftEye = 0.9f, rightEye = 0.9f))
        tracker.processFrame(frame(1200, leftEye = 0.1f, rightEye = 0.1f))
        assertEquals(LivenessStage.TURN_HEAD_CHALLENGE, tracker.processFrame(frame(1300, leftEye = 0.85f, rightEye = 0.85f)).stage)

        // Turn head -> look straight ahead -> countdown starts
        tracker.processFrame(frame(1400, yaw = 20f))
        val countdownStart = tracker.processFrame(frame(1500, yaw = 0f))
        assertEquals(LivenessStage.COUNTDOWN_READY, countdownStart.stage)
        assertEquals(3, countdownStart.countdownSeconds)

        // After 3 seconds -> auto capture triggers
        val capture = tracker.processFrame(frame(4600, yaw = 0f))
        assertEquals(LivenessStage.CAPTURE_TRIGGERED, capture.stage)
        assertTrue(capture.shouldAutoCapture)
    }

    @Test
    fun frameQualityAnalyzer_distinguishesDarkFlatFromSharpBright() {
        val darkFlat = ByteArray(64 * 64) { 10 }
        val (darkB, darkS) = FrameQualityAnalyzer.analyzeYPlane(darkFlat, 64, 64, 64)
        assertTrue(darkB < 30f)
        assertTrue(darkS < 2f)

        val checkerboard = ByteArray(64 * 64) { idx ->
            val x = idx % 64
            val y = idx / 64
            if ((x + y) % 2 == 0) 200.toByte() else 60.toByte()
        }
        val (brightB, sharpS) = FrameQualityAnalyzer.analyzeYPlane(checkerboard, 64, 64, 64)
        assertTrue(brightB > 100f)
        assertTrue(sharpS > 20f)
    }

    @Test
    fun shareMessageFormatter_includesDownloadLinkOnlyWhenValidHttpUrl() {
        val withoutLink = ShareMessageFormatter.formatMemberIdInvite("BD123456", "")
        assertTrue(withoutLink.contains("BD123456"))
        assertFalse(withoutLink.contains("Download Mini Match:"))

        val invalidLink = ShareMessageFormatter.formatMemberIdInvite("BD123456", "ftp://invalid.example")
        assertFalse(invalidLink.contains("Download Mini Match:"))

        val withValidLink = ShareMessageFormatter.formatMemberIdInvite(
            "BD123456",
            "https://play.google.com/store/apps/details?id=com.dating.bondly.app"
        )
        assertTrue(withValidLink.contains("BD123456"))
        assertTrue(withValidLink.contains("Download Mini Match: https://play.google.com/store/apps/details?id=com.dating.bondly.app"))

        assertTrue(AppLinksConfig.isValidHttpUrl("https://bondly.example"))
        assertTrue(AppLinksConfig.isValidHttpUrl("http://bondly.example"))
        assertFalse(AppLinksConfig.isValidHttpUrl("javascript:alert(1)"))
        assertFalse(AppLinksConfig.isValidHttpUrl(""))
    }

    @Test
    fun userProfileParser_newFieldsAndStepResolution() {
        val parsed = UserProfileParser.fromMap(
            "uid_1",
            mapOf(
                "userId" to "uid_1",
                "memberId" to "BD998877",
                "displayName" to "Riya",
                "age" to 24,
                "gender" to "Woman",
                "city" to "Kolkata",
                "state" to "West Bengal",
                "bio" to "Coffee lover and traveler",
                "interests" to listOf("Coffee", "Music", "Travel"),
                "maskedMobileNumber" to "9876543210",
                "mobileConfirmationStatus" to "in_app_confirmed",
                "profilePhotoUrls" to listOf("p1", "p2", "p3", "p4", "p5"),
                "primaryPhotoUrl" to "p3",
                "primaryPhotoIndex" to 2,
                "faceVerificationStatus" to "not_started",
                "faceVerificationAttempts" to 1,
                "profileCompleted" to false
            )
        )
        assertEquals("p3", parsed.primaryPhotoUrl)
        assertEquals(2, parsed.primaryPhotoIndex)
        assertEquals("p3", parsed.effectivePrimaryPhotoUrl)
        assertEquals(1, parsed.faceVerificationAttempts)
        assertEquals(4, UserProfileParser.determineInitialOnboardingStep(parsed))

        val satisfied = parsed.copy(faceVerificationStatus = "selfie_checked_client")
        assertEquals(5, UserProfileParser.determineInitialOnboardingStep(satisfied))

        val legacyCompleted = UserProfile(
            userId = "legacy_1",
            displayName = "Legacy",
            age = 27,
            gender = "Man",
            city = "Delhi",
            state = "Delhi",
            bio = "Legacy member bio",
            interests = listOf("Books", "Movies", "Travel"),
            maskedMobileNumber = "9876543210",
            mobileConfirmationStatus = "in_app_confirmed",
            profilePhotoUrls = listOf("p1", "p2", "p3", "p4", "p5"),
            profileCompleted = true
        )
        assertEquals(5, UserProfileParser.determineInitialOnboardingStep(legacyCompleted))
    }
}
