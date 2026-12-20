package com.example.verification

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetector
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.google.mlkit.vision.face.FaceLandmark
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume

/**
 * On-device ML Kit Face Detection helper for live selfie capture and reference photo comparison.
 * Processes all frames strictly in memory and never persists raw biometric images to disk or cloud.
 */
class LiveSelfieVerifier {

    private val options = FaceDetectorOptions.Builder()
        .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
        .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_ALL)
        .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL)
        .setMinFaceSize(0.18f)
        .enableTracking()
        .build()

    private val detector: FaceDetector = FaceDetection.getClient(options)

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    suspend fun detectFaces(inputImage: InputImage): List<Face> =
        suspendCancellableCoroutine { cont ->
            detector.process(inputImage)
                .addOnSuccessListener { faces ->
                    if (cont.isActive) cont.resume(faces)
                }
                .addOnFailureListener {
                    if (cont.isActive) cont.resume(emptyList())
                }
        }

    fun extractDescriptor(face: Face): FaceGeometryDescriptor? {
        val leftEye = face.getLandmark(FaceLandmark.LEFT_EYE)?.position ?: return null
        val rightEye = face.getLandmark(FaceLandmark.RIGHT_EYE)?.position ?: return null
        val noseBase = face.getLandmark(FaceLandmark.NOSE_BASE)?.position ?: return null
        val mouthLeft = face.getLandmark(FaceLandmark.MOUTH_LEFT)?.position ?: return null
        val mouthRight = face.getLandmark(FaceLandmark.MOUTH_RIGHT)?.position ?: return null
        val mouthBottom = face.getLandmark(FaceLandmark.MOUTH_BOTTOM)?.position ?: return null
        val leftCheek = face.getLandmark(FaceLandmark.LEFT_CHEEK)?.position
        val rightCheek = face.getLandmark(FaceLandmark.RIGHT_CHEEK)?.position
        val box = face.boundingBox

        return FaceGeometryDescriptor.fromPoints(
            boxWidth = box.width().toFloat(),
            boxHeight = box.height().toFloat(),
            leftEye = leftEye.x to leftEye.y,
            rightEye = rightEye.x to rightEye.y,
            noseBase = noseBase.x to noseBase.y,
            mouthLeft = mouthLeft.x to mouthLeft.y,
            mouthRight = mouthRight.x to mouthRight.y,
            mouthBottom = mouthBottom.x to mouthBottom.y,
            leftCheek = leftCheek?.let { it.x to it.y },
            rightCheek = rightCheek?.let { it.x to it.y }
        )
    }

    /**
     * Compares an in-memory captured selfie Bitmap against the user's 5 uploaded profile photo URLs.
     * Immediately recycles every decoded Bitmap after extracting landmark ratios so raw images
     * are never retained in memory or written to storage.
     */
    suspend fun verifySelfieAgainstPhotos(
        selfieBitmap: Bitmap,
        uploadedPhotoUrls: List<String>
    ): PhotoMatchEvaluation = withContext(Dispatchers.IO) {
        try {
            val selfieFaces = detectFaces(InputImage.fromBitmap(selfieBitmap, 0))
            if (selfieFaces.isEmpty()) {
                return@withContext PhotoMatchEvaluation(
                    passed = false,
                    referenceFacesDetected = 0,
                    totalPhotosChecked = uploadedPhotoUrls.size,
                    matchedPhotosCount = 0,
                    averageSimilarity = 0f,
                    issueCategory = FaceIssueCategory.NO_FACE,
                    message = "No clear face was detected in the captured selfie. Please face the camera in good lighting and try again."
                )
            }
            if (selfieFaces.size > 1) {
                return@withContext PhotoMatchEvaluation(
                    passed = false,
                    referenceFacesDetected = 0,
                    totalPhotosChecked = uploadedPhotoUrls.size,
                    matchedPhotosCount = 0,
                    averageSimilarity = 0f,
                    issueCategory = FaceIssueCategory.MULTIPLE_FACES,
                    message = "Multiple faces were detected in the selfie. Make sure only you are in the frame."
                )
            }

            val selfieDesc = extractDescriptor(selfieFaces.first())
                ?: return@withContext PhotoMatchEvaluation(
                    passed = false,
                    referenceFacesDetected = 0,
                    totalPhotosChecked = uploadedPhotoUrls.size,
                    matchedPhotosCount = 0,
                    averageSimilarity = 0f,
                    issueCategory = FaceIssueCategory.PROCESSING_ERROR,
                    message = "Could not measure facial landmarks on the selfie. Keep your face straight, well-lit, and unobstructed."
                )

            val referenceDescriptors = mutableListOf<FaceGeometryDescriptor>()
            var downloadFailures = 0

            for (url in uploadedPhotoUrls.take(5)) {
                val bmp = downloadBitmapBounded(url)
                if (bmp == null) {
                    downloadFailures++
                    continue
                }
                try {
                    val faces = detectFaces(InputImage.fromBitmap(bmp, 0))
                    if (faces.size == 1) {
                        extractDescriptor(faces.first())?.let { referenceDescriptors.add(it) }
                    }
                } finally {
                    if (!bmp.isRecycled) bmp.recycle()
                }
            }

            FaceGeometryMatcher.evaluateAgainstReferences(
                selfie = selfieDesc,
                references = referenceDescriptors,
                totalPhotosChecked = uploadedPhotoUrls.size,
                downloadFailures = downloadFailures
            )
        } catch (e: Exception) {
            PhotoMatchEvaluation(
                passed = false,
                referenceFacesDetected = 0,
                totalPhotosChecked = uploadedPhotoUrls.size,
                matchedPhotosCount = 0,
                averageSimilarity = 0f,
                issueCategory = FaceIssueCategory.PROCESSING_ERROR,
                message = "Processing error while comparing photos: ${e.localizedMessage ?: "Please try again."}"
            )
        }
    }

    private fun downloadBitmapBounded(url: String): Bitmap? {
        if (!url.startsWith("https://") && !url.startsWith("http://")) return null
        return try {
            val req = Request.Builder().url(url).build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                var sampleSize = 1
                while (bounds.outWidth / sampleSize > 1024 || bounds.outHeight / sampleSize > 1024) {
                    sampleSize *= 2
                }
                val decodeOpts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeOpts)
            }
        } catch (_: Exception) {
            null
        }
    }

    fun rotateAndMirror(bitmap: Bitmap, rotationDegrees: Int): Bitmap {
        val matrix = Matrix().apply {
            if (rotationDegrees != 0) postRotate(rotationDegrees.toFloat())
            postScale(-1f, 1f) // mirror front camera selfie
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun close() {
        try {
            detector.close()
        } catch (_: Exception) {}
    }
}
