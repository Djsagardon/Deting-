package com.example.verification

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.sqrt

/**
 * Non-biometric status values stored in Firestore under users/{uid}.faceVerificationStatus.
 * Notice: client apps ONLY ever write 'selfie_checked_client', 'failed_retryable', 'consent_given',
 * or 'manual_review_requested' — NEVER 'verified' (which remains strictly admin/server controlled).
 */
object FaceVerificationStatus {
    const val NOT_STARTED = "not_started"
    const val CONSENT_GIVEN = "consent_given"
    const val SELFIE_CHECKED_CLIENT = "selfie_checked_client"
    const val FAILED_RETRYABLE = "failed_retryable"
    const val MANUAL_REVIEW_REQUESTED = "manual_review_requested"
    const val VERIFIED = "verified"

    const val METHOD_MLKIT_ON_DEVICE = "mlkit_on_device_geometry_liveness_v1"

    fun isStepSatisfied(status: String): Boolean {
        return status in setOf(
            SELFIE_CHECKED_CLIENT,
            MANUAL_REVIEW_REQUESTED,
            VERIFIED
        )
    }
}

enum class FaceIssueCategory {
    CAMERA_PERMISSION,
    CAMERA_ERROR,
    POOR_LIGHTING_DARK,
    POOR_LIGHTING_BRIGHT,
    BLURRY_IMAGE,
    NO_FACE,
    MULTIPLE_FACES,
    FACE_TOO_FAR,
    FACE_TOO_CLOSE,
    FACE_OFF_CENTER,
    HEAD_TILTED,
    LIVENESS_NOT_COMPLETED,
    NETWORK_ERROR,
    PROCESSING_ERROR,
    INSUFFICIENT_REFERENCE_FACES,
    FACE_MISMATCH
}

/**
 * Normalized 2D facial landmark proportion vector derived from ML Kit face landmarks.
 * This compares facial geometry ratios rather than raw image pixels.
 *
 * LIMITATION: On the Firebase Spark (Free) plan without a dedicated neural face-embedding
 * model (e.g., MobileFaceNet/ArcFace) or server-side verification API, landmark geometry is a
 * preliminary consistency check and NOT equivalent to production-grade biometric recognition.
 */
data class FaceGeometryDescriptor(
    val faceAspectRatio: Float,
    val eyeSpanOverWidth: Float,
    val eyeToNoseOverHeight: Float,
    val noseToMouthOverHeight: Float,
    val mouthWidthOverEyeSpan: Float,
    val leftEyeToMouthOverEyeSpan: Float,
    val rightEyeToMouthOverEyeSpan: Float,
    val cheekSpanOverHeight: Float
) {
    fun toVector(): FloatArray = floatArrayOf(
        faceAspectRatio,
        eyeSpanOverWidth,
        eyeToNoseOverHeight,
        noseToMouthOverHeight,
        mouthWidthOverEyeSpan,
        leftEyeToMouthOverEyeSpan,
        rightEyeToMouthOverEyeSpan,
        cheekSpanOverHeight
    )

    companion object {
        fun fromPoints(
            boxWidth: Float,
            boxHeight: Float,
            leftEye: Pair<Float, Float>,
            rightEye: Pair<Float, Float>,
            noseBase: Pair<Float, Float>,
            mouthLeft: Pair<Float, Float>,
            mouthRight: Pair<Float, Float>,
            mouthBottom: Pair<Float, Float>,
            leftCheek: Pair<Float, Float>?,
            rightCheek: Pair<Float, Float>?
        ): FaceGeometryDescriptor? {
            if (boxWidth <= 1f || boxHeight <= 1f) return null
            val eyeSpan = dist(leftEye, rightEye)
            if (eyeSpan <= 1f) return null

            val midEye = (leftEye.first + rightEye.first) / 2f to (leftEye.second + rightEye.second) / 2f
            val midMouth = (mouthLeft.first + mouthRight.first) / 2f to (mouthLeft.second + mouthRight.second) / 2f
            val mouthWidth = dist(mouthLeft, mouthRight)
            val cheekSpan = if (leftCheek != null && rightCheek != null) {
                dist(leftCheek, rightCheek)
            } else {
                boxWidth * 0.78f
            }

            return FaceGeometryDescriptor(
                faceAspectRatio = (boxWidth / boxHeight).coerceIn(0.4f, 1.8f),
                eyeSpanOverWidth = (eyeSpan / boxWidth).coerceIn(0.15f, 0.9f),
                eyeToNoseOverHeight = (dist(midEye, noseBase) / boxHeight).coerceIn(0.1f, 0.7f),
                noseToMouthOverHeight = (dist(noseBase, mouthBottom) / boxHeight).coerceIn(0.05f, 0.6f),
                mouthWidthOverEyeSpan = (mouthWidth / eyeSpan).coerceIn(0.3f, 1.6f),
                leftEyeToMouthOverEyeSpan = (dist(leftEye, midMouth) / eyeSpan).coerceIn(0.6f, 2.5f),
                rightEyeToMouthOverEyeSpan = (dist(rightEye, midMouth) / eyeSpan).coerceIn(0.6f, 2.5f),
                cheekSpanOverHeight = (cheekSpan / boxHeight).coerceIn(0.3f, 1.4f)
            )
        }

        private fun dist(a: Pair<Float, Float>, b: Pair<Float, Float>): Float {
            return hypot((a.first - b.first).toDouble(), (a.second - b.second).toDouble()).toFloat()
        }
    }
}

data class PhotoMatchEvaluation(
    val passed: Boolean,
    val referenceFacesDetected: Int,
    val totalPhotosChecked: Int,
    val matchedPhotosCount: Int,
    val averageSimilarity: Float,
    val issueCategory: FaceIssueCategory? = null,
    val message: String
)

object FaceGeometryMatcher {
    private const val MAX_WEIGHTED_DIFF = 0.24f
    private const val MIN_SIMILARITY_SCORE = 0.76f
    private const val MIN_MATCHED_REFERENCES = 2
    private const val MIN_USABLE_REFERENCES = 2

    private val weights = floatArrayOf(1.0f, 1.3f, 1.3f, 1.1f, 1.2f, 1.0f, 1.0f, 0.8f)

    fun similarity(a: FaceGeometryDescriptor, b: FaceGeometryDescriptor): Float {
        val va = a.toVector()
        val vb = b.toVector()
        var weightedDiffSum = 0f
        var weightSum = 0f
        for (i in va.indices) {
            val denom = maxOf(0.15f, (abs(va[i]) + abs(vb[i])) / 2f)
            weightedDiffSum += weights[i] * (abs(va[i] - vb[i]) / denom)
            weightSum += weights[i]
        }
        val normalizedError = if (weightSum > 0f) weightedDiffSum / weightSum else 1f
        return (1f - normalizedError).coerceIn(0f, 1f)
    }

    fun evaluateAgainstReferences(
        selfie: FaceGeometryDescriptor,
        references: List<FaceGeometryDescriptor>,
        totalPhotosChecked: Int,
        downloadFailures: Int
    ): PhotoMatchEvaluation {
        if (references.size < MIN_USABLE_REFERENCES) {
            val isNetwork = downloadFailures >= 3
            return PhotoMatchEvaluation(
                passed = false,
                referenceFacesDetected = references.size,
                totalPhotosChecked = totalPhotosChecked,
                matchedPhotosCount = 0,
                averageSimilarity = 0f,
                issueCategory = if (isNetwork) FaceIssueCategory.NETWORK_ERROR else FaceIssueCategory.INSUFFICIENT_REFERENCE_FACES,
                message = if (isNetwork) {
                    "Could not load your uploaded profile photos to compare. Check your internet connection and retry."
                } else {
                    "Could not detect a clear front-facing face in at least 2 of your uploaded photos. Please make sure your photos clearly show your face or request manual review."
                }
            )
        }

        val scores = references.map { similarity(selfie, it) }
        val matched = scores.count { it >= MIN_SIMILARITY_SCORE }
        val avg = scores.average().toFloat()
        val minRequiredMatches = if (references.size >= 4) 3 else MIN_MATCHED_REFERENCES

        val passed = matched >= minRequiredMatches && avg >= (1f - MAX_WEIGHTED_DIFF)
        return if (passed) {
            PhotoMatchEvaluation(
                passed = true,
                referenceFacesDetected = references.size,
                totalPhotosChecked = totalPhotosChecked,
                matchedPhotosCount = matched,
                averageSimilarity = avg,
                issueCategory = null,
                message = "On-device face geometry check passed ($matched of ${references.size} clear photos aligned)."
            )
        } else {
            PhotoMatchEvaluation(
                passed = false,
                referenceFacesDetected = references.size,
                totalPhotosChecked = totalPhotosChecked,
                matchedPhotosCount = matched,
                averageSimilarity = avg,
                issueCategory = FaceIssueCategory.FACE_MISMATCH,
                message = "Your live selfie did not sufficiently match your uploaded profile photos ($matched of ${references.size} aligned). Ensure good lighting, remove sunglasses/masks, and retry."
            )
        }
    }
}

enum class LivenessStage {
    POSITION_FACE,
    BLINK_CHALLENGE,
    TURN_HEAD_CHALLENGE,
    COUNTDOWN_READY,
    CAPTURE_TRIGGERED
}

data class LivenessFrameInput(
    val faceCount: Int,
    val centerXNorm: Float, // 0..1 relative to frame width
    val centerYNorm: Float, // 0..1 relative to frame height
    val faceWidthNorm: Float, // 0..1 relative to frame width
    val yawDegrees: Float,
    val rollDegrees: Float,
    val leftEyeOpenProb: Float?,
    val rightEyeOpenProb: Float?,
    val brightness: Float, // 0..255
    val sharpnessScore: Float, // gradient variance
    val timestampMs: Long
)

data class LivenessUpdate(
    val stage: LivenessStage,
    val prompt: String,
    val issue: FaceIssueCategory? = null,
    val countdownSeconds: Int? = null,
    val shouldAutoCapture: Boolean = false
)

/**
 * Stateful active challenge-response liveness helper.
 * Requires a centered face, acceptable lighting/sharpness, a natural blink transition,
 * and a slight head turn before running a 3-second countdown to auto-capture.
 */
class LivenessChallengeTracker(
    private val minBrightness: Float = 52f,
    private val maxBrightness: Float = 225f,
    private val minSharpness: Float = 14f,
    private val countdownDurationMs: Long = 3_000L
) {
    private var stage: LivenessStage = LivenessStage.POSITION_FACE
    private var sawEyesOpen: Boolean = false
    private var sawEyesClosed: Boolean = false
    private var turnCompleted: Boolean = false
    private var countdownStartMs: Long = 0L

    fun reset() {
        stage = LivenessStage.POSITION_FACE
        sawEyesOpen = false
        sawEyesClosed = false
        turnCompleted = false
        countdownStartMs = 0L
    }

    fun processFrame(input: LivenessFrameInput): LivenessUpdate {
        if (input.brightness < minBrightness) {
            countdownStartMs = 0L
            return LivenessUpdate(stage, "Move to brighter lighting", FaceIssueCategory.POOR_LIGHTING_DARK)
        }
        if (input.brightness > maxBrightness) {
            countdownStartMs = 0L
            return LivenessUpdate(stage, "Reduce harsh backlight", FaceIssueCategory.POOR_LIGHTING_BRIGHT)
        }
        if (input.faceCount == 0) {
            countdownStartMs = 0L
            return LivenessUpdate(LivenessStage.POSITION_FACE, "Center your face inside the oval", FaceIssueCategory.NO_FACE)
        }
        if (input.faceCount > 1) {
            countdownStartMs = 0L
            return LivenessUpdate(LivenessStage.POSITION_FACE, "Only one person should be in frame", FaceIssueCategory.MULTIPLE_FACES)
        }
        if (input.faceWidthNorm < 0.28f) {
            countdownStartMs = 0L
            return LivenessUpdate(stage, "Move slightly closer", FaceIssueCategory.FACE_TOO_FAR)
        }
        if (input.faceWidthNorm > 0.78f) {
            countdownStartMs = 0L
            return LivenessUpdate(stage, "Move slightly farther back", FaceIssueCategory.FACE_TOO_CLOSE)
        }
        if (input.centerXNorm !in 0.28f..0.72f || input.centerYNorm !in 0.25f..0.75f) {
            countdownStartMs = 0L
            return LivenessUpdate(stage, "Align your face inside the oval guide", FaceIssueCategory.FACE_OFF_CENTER)
        }
        if (abs(input.rollDegrees) > 18f) {
            countdownStartMs = 0L
            return LivenessUpdate(stage, "Keep your head level", FaceIssueCategory.HEAD_TILTED)
        }
        if (input.sharpnessScore < minSharpness) {
            countdownStartMs = 0L
            return LivenessUpdate(stage, "Hold still — image is blurry", FaceIssueCategory.BLURRY_IMAGE)
        }

        val leftOpen = input.leftEyeOpenProb
        val rightOpen = input.rightEyeOpenProb

        return when (stage) {
            LivenessStage.POSITION_FACE -> {
                stage = LivenessStage.BLINK_CHALLENGE
                LivenessUpdate(stage, "Great! Now blink both eyes once")
            }

            LivenessStage.BLINK_CHALLENGE -> {
                if (leftOpen != null && rightOpen != null) {
                    val avgEye = (leftOpen + rightOpen) / 2f
                    if (!sawEyesOpen && avgEye > 0.65f) {
                        sawEyesOpen = true
                    } else if (sawEyesOpen && !sawEyesClosed && avgEye < 0.28f) {
                        sawEyesClosed = true
                    } else if (sawEyesClosed && avgEye > 0.60f) {
                        stage = LivenessStage.TURN_HEAD_CHALLENGE
                        return LivenessUpdate(stage, "Nice blink! Now gently turn your head slightly left or right")
                    }
                }
                LivenessUpdate(stage, if (sawEyesClosed) "Open your eyes naturally" else "Blink both eyes once")
            }

            LivenessStage.TURN_HEAD_CHALLENGE -> {
                if (abs(input.yawDegrees) >= 14f) {
                    turnCompleted = true
                }
                if (turnCompleted && abs(input.yawDegrees) <= 10f) {
                    stage = LivenessStage.COUNTDOWN_READY
                    countdownStartMs = input.timestampMs
                    return LivenessUpdate(
                        stage = stage,
                        prompt = "Hold still — capturing automatically",
                        countdownSeconds = 3
                    )
                }
                LivenessUpdate(
                    stage,
                    if (turnCompleted) "Now look straight ahead" else "Slowly turn your head left or right"
                )
            }

            LivenessStage.COUNTDOWN_READY -> {
                if (abs(input.yawDegrees) > 15f) {
                    countdownStartMs = input.timestampMs
                    return LivenessUpdate(stage, "Look straight ahead to capture", FaceIssueCategory.HEAD_TILTED, 3)
                }
                if (countdownStartMs <= 0L) {
                    countdownStartMs = input.timestampMs
                }
                val elapsed = input.timestampMs - countdownStartMs
                val remaining = ((countdownDurationMs - elapsed + 999L) / 1000L).toInt().coerceAtLeast(0)
                if (elapsed >= countdownDurationMs) {
                    stage = LivenessStage.CAPTURE_TRIGGERED
                    LivenessUpdate(stage, "Capturing selfie...", countdownSeconds = 0, shouldAutoCapture = true)
                } else {
                    LivenessUpdate(stage, "Hold still — capturing in $remaining", countdownSeconds = remaining)
                }
            }

            LivenessStage.CAPTURE_TRIGGERED -> {
                LivenessUpdate(stage, "Verifying live selfie...", countdownSeconds = 0, shouldAutoCapture = false)
            }
        }
    }
}

object FrameQualityAnalyzer {
    /**
     * Computes mean luma (0..255) and a fast Sobel/neighbor-gradient sharpness estimate
     * over a subsampled Y-plane array.
     */
    fun analyzeYPlane(yBytes: ByteArray, width: Int, height: Int, rowStride: Int): Pair<Float, Float> {
        if (width < 4 || height < 4 || yBytes.isEmpty()) return 128f to 25f
        val step = maxOf(1, minOf(width, height) / 64)
        var sum = 0.0
        var gradSum = 0.0
        var count = 0
        var y = 0
        while (y < height - step) {
            var x = 0
            while (x < width - step) {
                val idx = y * rowStride + x
                val idxRight = y * rowStride + (x + step)
                val idxDown = (y + step) * rowStride + x
                if (idxDown < yBytes.size && idxRight < yBytes.size) {
                    val v = yBytes[idx].toInt() and 0xFF
                    val vr = yBytes[idxRight].toInt() and 0xFF
                    val vd = yBytes[idxDown].toInt() and 0xFF
                    sum += v
                    gradSum += abs(vr - v) + abs(vd - v)
                    count++
                }
                x += step
            }
            y += step
        }
        if (count == 0) return 128f to 25f
        val brightness = (sum / count).toFloat()
        val sharpness = (gradSum / count).toFloat()
        return brightness to sharpness
    }

    /**
     * Variance-based sharpness check on an RGB Bitmap for captured selfie validation.
     */
    fun analyzeRgbSharpness(pixels: IntArray, width: Int, height: Int): Pair<Float, Float> {
        if (width < 4 || height < 4 || pixels.isEmpty()) return 128f to 25f
        val step = maxOf(1, minOf(width, height) / 64)
        var sum = 0.0
        var sqDiffSum = 0.0
        var count = 0
        var y = 0
        while (y < height - step) {
            var x = 0
            while (x < width - step) {
                val lum = luminance(pixels[y * width + x])
                val lumR = luminance(pixels[y * width + (x + step)])
                val lumD = luminance(pixels[(y + step) * width + x])
                val diff = abs(lumR - lum) + abs(lumD - lum)
                sum += lum
                sqDiffSum += diff
                count++
                x += step
            }
            y += step
        }
        if (count == 0) return 128f to 25f
        val brightness = (sum / count).toFloat()
        val sharpness = (sqDiffSum / count).toFloat()
        return brightness to sqrt(sharpness * sharpness).toFloat()
    }

    private fun luminance(argb: Int): Float {
        val r = (argb shr 16) and 0xFF
        val g = (argb shr 8) and 0xFF
        val b = argb and 0xFF
        return 0.299f * r + 0.587f * g + 0.114f * b
    }
}
