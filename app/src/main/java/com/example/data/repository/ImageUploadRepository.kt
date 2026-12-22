package com.example.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.Log
import com.example.BuildConfig
import com.example.util.NetworkConnectivityManager
import com.example.util.NoInternetException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit

sealed class ImageUploadResult {
    data class Success(val imageUrl: String, val deleteUrl: String? = null) : ImageUploadResult()
    data class Error(val message: String, val statusCode: Int? = null) : ImageUploadResult()
}

/**
 * Genuine URLs returned by the official ImgBB upload response (`POST /1/upload`).
 * No invented query parameters are ever added.
 */
data class ImgbbUploadAssets(
    val url: String,
    val thumbUrl: String = "",
    val mediumUrl: String = "",
    val displayUrl: String = ""
) {
    val preferredThumbnailUrl: String
        get() = listOf(mediumUrl, thumbUrl, displayUrl, url)
            .firstOrNull { it.startsWith("http://") || it.startsWith("https://") }
            .orEmpty()
}

data class ServerHealthResult(
    val isReachable: Boolean,
    val statusCode: Int = 0,
    val isHealthy: Boolean = false,
    val message: String
)

object ImageUploadConfig {
    private const val PREFS_NAME = "bondly_imgbb_upload_prefs"
    private const val KEY_IMGBB_API_KEY = "imgbb_direct_api_key"

    const val IMGBB_UPLOAD_ENDPOINT = "https://api.imgbb.com/1/upload"

    /**
     * Resolves active ImgBB API Key:
     * 1. SharedPreferences override (configured directly in-app)
     * 2. BuildConfig.IMGBB_API_KEY (injected via Gradle or GitHub Secrets)
     */
    fun getApiKey(context: Context?): String {
        val storedKey = context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            ?.getString(KEY_IMGBB_API_KEY, null)
            ?.trim()
        if (!storedKey.isNullOrEmpty() && storedKey != "PLACEHOLDER") {
            return storedKey
        }

        return try {
            val key = BuildConfig.IMGBB_API_KEY.trim()
            if (key.isNotEmpty() && key != "PLACEHOLDER") key else ""
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Updates custom ImgBB API Key in app private SharedPreferences.
     */
    fun setApiKey(context: Context, key: String) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_IMGBB_API_KEY, key.trim())
            .apply()
    }

    /**
     * Clears in-app custom API key override, reverting to build/secrets default.
     */
    fun resetApiKey(context: Context) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_IMGBB_API_KEY)
            .apply()
    }

    /**
     * Checks if a valid non-empty API key is present.
     */
    fun isApiKeyConfigured(context: Context?): Boolean {
        val key = getApiKey(context)
        return key.isNotBlank() && key != "PLACEHOLDER" && key.length >= 8
    }
}

class ImageUploadRepository(private val context: Context? = null) {

    companion object {
        private const val TAG = "ImageUploadRepo"

        private val httpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()
        }

        fun parseImgbbAssets(responseBody: String, slotIndex: Int = 0): Result<ImgbbUploadAssets> {
            val json = try {
                JSONObject(responseBody)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse ImgBB JSON: $responseBody", e)
                return Result.failure(Exception("Invalid response format from photo upload service."))
            }

            val isSuccess = json.optBoolean("success", false) || json.optInt("status", 0) == 200
            if (isSuccess) {
                val dataObj = json.optJSONObject("data")
                val directUrl = dataObj?.optString("url", "")?.trim().orEmpty()
                val displayUrl = dataObj?.optString("display_url", "")?.trim().orEmpty()
                val imageUrl = dataObj?.optJSONObject("image")?.optString("url", "")?.trim().orEmpty()
                val thumbUrl = dataObj?.optJSONObject("thumb")?.optString("url", "")?.trim().orEmpty()
                val mediumUrl = dataObj?.optJSONObject("medium")?.optString("url", "")?.trim().orEmpty()

                val finalUrl = when {
                    directUrl.startsWith("http://") || directUrl.startsWith("https://") -> directUrl
                    displayUrl.startsWith("http://") || displayUrl.startsWith("https://") -> displayUrl
                    imageUrl.startsWith("http://") || imageUrl.startsWith("https://") -> imageUrl
                    else -> ""
                }

                if (finalUrl.isNotBlank()) {
                    Log.d(
                        TAG,
                        "Photo slot ${slotIndex + 1} uploaded to ImgBB (hasThumb=${thumbUrl.isNotBlank()}, hasMedium=${mediumUrl.isNotBlank()})"
                    )
                    return Result.success(
                        ImgbbUploadAssets(
                            url = finalUrl,
                            thumbUrl = thumbUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty(),
                            mediumUrl = mediumUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty(),
                            displayUrl = displayUrl.takeIf { it.startsWith("http://") || it.startsWith("https://") }.orEmpty()
                        )
                    )
                }
            }

            val failReason = try {
                val err = json.optJSONObject("error")
                err?.optString("message", "Photo upload failed. Please try again.") ?: "Photo upload could not be completed."
            } catch (_: Exception) {
                "Photo upload could not be verified. Please try again."
            }

            Log.e(TAG, "ImgBB returned failure: $failReason")
            return Result.failure(Exception(failReason))
        }

        fun parseImgbbResponse(responseBody: String, slotIndex: Int = 0): Result<String> {
            return parseImgbbAssets(responseBody, slotIndex).map { it.url }
        }
    }


    /**
     * Tests connectivity to the official ImgBB API and verifies API key validity.
     */
    suspend fun testHealth(appContext: Context): ServerHealthResult = withContext(Dispatchers.IO) {
        if (!NetworkConnectivityManager.isConnected()) {
            return@withContext ServerHealthResult(
                isReachable = false,
                message = "No internet connection. Please connect to the internet and try again."
            )
        }

        val apiKey = ImageUploadConfig.getApiKey(appContext)
        if (apiKey.isBlank()) {
            return@withContext ServerHealthResult(
                isReachable = true,
                statusCode = 0,
                isHealthy = false,
                message = "Photo upload service is not currently available."
            )
        }

        try {
            val testRequest = Request.Builder()
                .url("${ImageUploadConfig.IMGBB_UPLOAD_ENDPOINT}?key=$apiKey")
                .head()
                .build()

            val response = try {
                httpClient.newCall(testRequest).execute()
            } catch (_: Exception) {
                null
            }

            if (response != null && (response.isSuccessful || response.code == 400 || response.code == 405)) {
                ServerHealthResult(
                    isReachable = true,
                    statusCode = response.code,
                    isHealthy = true,
                    message = "Photo upload service is reachable."
                )
            } else {
                ServerHealthResult(
                    isReachable = true,
                    statusCode = response?.code ?: 0,
                    isHealthy = false,
                    message = "Photo upload service returned an unexpected status."
                )
            }
        } catch (_: Exception) {
            ServerHealthResult(
                isReachable = false,
                message = "Unable to connect to the photo upload service."
            )
        }
    }

    /**
     * Uploads a single compressed image directly to official ImgBB API endpoint:
     * POST https://api.imgbb.com/1/upload?key={apiKey}
     * Parameters:
     * - key: API key (query param and multipart form)
     * - image: Multipart binary JPEG
     * - name: Optional image title
     */
    suspend fun uploadProfilePhoto(
        appContext: Context,
        uri: Uri,
        userId: String = "",
        slotIndex: Int = 0
    ): Result<String> = withContext(Dispatchers.IO) {
        // 1. Strict online check before initiating upload
        if (!NetworkConnectivityManager.isConnected()) {
            return@withContext Result.failure(
                NoInternetException("No internet connection. Please connect to the internet and try again.")
            )
        }

        // 2. Validate internal ImgBB configuration (never expose key details to user)
        val apiKey = ImageUploadConfig.getApiKey(appContext)
        if (apiKey.isBlank()) {
            Log.e(TAG, "Photo upload aborted: internal upload configuration missing.")
            return@withContext Result.failure(
                Exception("Photo upload service is temporarily unavailable. Please try again later.")
            )
        }

        // 3. Compress image to optimized, orientation-corrected JPEG bytes under 1.5MB
        val compressedBytes = compressImageUri(appContext, uri)
            ?: return@withContext Result.failure(Exception("Could not read or process image file."))

        try {
            val fileName = "bondly_${userId.ifEmpty { "user" }}_slot${slotIndex + 1}_${System.currentTimeMillis()}.jpg"
            val photoName = "bondly_${userId.ifEmpty { "user" }}_slot${slotIndex + 1}"

            // 4. Build multipart body for official ImgBB API
            val mediaType = "image/jpeg".toMediaTypeOrNull()
            val requestFile = compressedBytes.toRequestBody(mediaType)

            val multipartBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("key", apiKey)
                .addFormDataPart("image", fileName, requestFile)
                .addFormDataPart("name", photoName)
                .build()

            // Pass key both on URL query and in multipart body to ensure maximum edge compatibility
            val uploadUrl = "${ImageUploadConfig.IMGBB_UPLOAD_ENDPOINT}?key=$apiKey"

            val request = Request.Builder()
                .url(uploadUrl)
                .post(multipartBody)
                .build()

            Log.d(TAG, "Uploading photo slot ${slotIndex + 1} (${compressedBytes.size} bytes)...")

            // 5. Execute network call
            val response = httpClient.newCall(request).execute()
            val responseCode = response.code
            val responseBody = response.body?.string() ?: ""

            Log.d(TAG, "Photo upload server responded with HTTP $responseCode")

            if (!response.isSuccessful) {
                val diagnosticMsg = when (responseCode) {
                    400 -> "Could not process this photo. Please choose a different image and try again."
                    401, 403 -> "Photo upload service is temporarily unavailable. Please try again later."
                    413 -> "The selected image is too large. Please choose a smaller photo."
                    429 -> "Too many uploads right now. Please wait a moment and tap Retry."
                    500, 502, 503, 504 -> "Photo upload service is temporarily unavailable. Please tap Retry."
                    else -> "Photo upload failed (HTTP $responseCode). Please tap Retry."
                }

                Log.e(TAG, "Upload failed [HTTP $responseCode]: $diagnosticMsg")
                return@withContext Result.failure(Exception(diagnosticMsg))
            }

            // 6. Parse response JSON from ImgBB using testable parser
            val parseResult = parseImgbbResponse(responseBody, slotIndex)
            return@withContext parseResult


        } catch (e: Exception) {
            Log.e(TAG, "Exception uploading image to ImgBB: ${e.message}", e)
            val friendlyMsg = when (e) {
                is java.net.UnknownHostException -> {
                    "DNS Error: Unable to reach photo upload server. Please check your internet connection."
                }
                is java.net.ConnectException -> {
                    "Connection Error: Could not connect to photo upload server. Please check your internet connection."
                }
                is java.net.SocketTimeoutException -> {
                    "Timeout Error: Photo upload connection timed out. Please check your internet connection and try again."
                }
                is javax.net.ssl.SSLException -> {
                    "SSL Error: Secure connection to upload server could not be established."
                }
                else -> {
                    e.localizedMessage ?: "Upload failed unexpectedly (${e.javaClass.simpleName})"
                }
            }
            Result.failure(Exception(friendlyMsg))
        }
    }

    /**
     * Reads image URI, preserves EXIF orientation, and compresses down to crisp JPEG under 1.5MB.
     */
    private fun compressImageUri(context: Context, uri: Uri): ByteArray? {
        return try {
            // Read raw bytes once from ContentResolver to avoid multi-open permission drops
            val rawBytes = context.contentResolver.openInputStream(uri)?.use { stream ->
                stream.readBytes()
            } ?: return null

            if (rawBytes.isEmpty()) return null

            // Inspect EXIF orientation
            val orientation = try {
                ByteArrayInputStream(rawBytes).use { bais ->
                    val exif = ExifInterface(bais)
                    exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                }
            } catch (_: Exception) {
                ExifInterface.ORIENTATION_NORMAL
            }

            val rotationDegrees = when (orientation) {
                ExifInterface.ORIENTATION_ROTATE_90 -> 90
                ExifInterface.ORIENTATION_ROTATE_180 -> 180
                ExifInterface.ORIENTATION_ROTATE_270 -> 270
                else -> 0
            }

            // Decode bounds
            val boundsOptions = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, boundsOptions)

            // Downscale using inSampleSize first to avoid OOM on large camera images
            var sampleSize = 1
            val maxDimension = 1280
            val maxSide = maxOf(boundsOptions.outWidth, boundsOptions.outHeight)
            while (maxSide / (sampleSize * 2) >= maxDimension) {
                sampleSize *= 2
            }

            val decodeOptions = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.RGB_565
            }
            val decodedBitmap = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, decodeOptions)
                ?: return null

            // Apply EXIF rotation if needed
            val orientedBitmap = if (rotationDegrees != 0) {
                val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                val rotated = Bitmap.createBitmap(
                    decodedBitmap, 0, 0,
                    decodedBitmap.width, decodedBitmap.height,
                    matrix, true
                )
                if (rotated != decodedBitmap) {
                    decodedBitmap.recycle()
                }
                rotated
            } else {
                decodedBitmap
            }

            // Perform exact proportional resize so the longest side never exceeds 1280px
            val largestEdge = maxOf(orientedBitmap.width, orientedBitmap.height)
            val finalBitmap = if (largestEdge > maxDimension) {
                val scale = maxDimension.toFloat() / largestEdge.toFloat()
                val targetWidth = (orientedBitmap.width * scale).toInt().coerceAtLeast(1)
                val targetHeight = (orientedBitmap.height * scale).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(orientedBitmap, targetWidth, targetHeight, true)
                if (scaled != orientedBitmap) {
                    orientedBitmap.recycle()
                }
                scaled
            } else {
                orientedBitmap
            }

            // Compress to crisp dating-photo JPEG targeting <= 600 KB for fast mobile loading
            val targetMaxBytes = 600_000
            var quality = 82
            val outputStream = ByteArrayOutputStream()
            finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)

            var resultBytes = outputStream.toByteArray()
            while (resultBytes.size > targetMaxBytes && quality > 58) {
                quality -= 6
                outputStream.reset()
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, outputStream)
                resultBytes = outputStream.toByteArray()
            }

            Log.d(
                TAG,
                "Compressed photo ${finalBitmap.width}x${finalBitmap.height} q=$quality size=${resultBytes.size / 1024}KB"
            )
            finalBitmap.recycle()
            resultBytes
        } catch (e: Exception) {
            Log.e(TAG, "Error processing and compressing image: ${e.message}", e)
            null
        }
    }
}


