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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.URI
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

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
            .firstOrNull { ImageUploadRepository.isValidHttpImageUrl(it) }
            .orEmpty()
}

data class ServerHealthResult(
    val isReachable: Boolean,
    val statusCode: Int = 0,
    val isHealthy: Boolean = false,
    val message: String
)

data class CompressedImagePayload(
    val bytes: ByteArray? = null,
    val file: File? = null,
    val width: Int = 0,
    val height: Int = 0,
    val quality: Int = ImageUploadRepository.DEFAULT_JPEG_QUALITY
) {
    val sizeBytes: Long
        get() = file?.length() ?: bytes?.size?.toLong() ?: 0L
}

object ImageUploadConfig {
    private const val PREFS_NAME = "bondly_imgbb_upload_prefs"
    private const val KEY_IMGBB_API_KEY = "imgbb_direct_api_key"

    const val IMGBB_UPLOAD_ENDPOINT = "https://api.imgbb.com/1/upload"

    internal fun sanitizeApiKey(raw: String?): String {
        if (raw == null) return ""
        var v = raw.trim().replace("\r", "").replace("\n", "")
        while (v.length >= 2 &&
            ((v.startsWith("\"") && v.endsWith("\"")) || (v.startsWith("'") && v.endsWith("'")))
        ) {
            v = v.substring(1, v.length - 1).trim()
        }
        return if (v.isNotEmpty() && v != "PLACEHOLDER") v else ""
    }

    /**
     * Resolves active ImgBB API Key:
     * 1. SharedPreferences override (configured directly in-app)
     * 2. BuildConfig.IMGBB_API_KEY (injected via Gradle or GitHub Secrets)
     */
    fun getApiKey(context: Context?): String {
        val storedKey = sanitizeApiKey(
            context?.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                ?.getString(KEY_IMGBB_API_KEY, null)
        )
        if (storedKey.isNotEmpty()) {
            return storedKey
        }

        return try {
            sanitizeApiKey(BuildConfig.IMGBB_API_KEY)
        } catch (_: Exception) {
            ""
        }
    }

    /**
     * Updates custom ImgBB API Key in app private SharedPreferences.
     */
    fun setApiKey(context: Context, key: String) {
        val sanitized = sanitizeApiKey(key)
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_IMGBB_API_KEY, sanitized)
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
        return key.isNotBlank() && key.length >= 8
    }
}

/**
 * Streaming multipart RequestBody that reports real byte-level upload progress
 * without converting binary JPEGs into Base64.
 */
internal class ProgressRequestBody(
    private val contentType: MediaType,
    private val sourceFile: File? = null,
    private val sourceBytes: ByteArray? = null,
    private val onProgress: ((bytesWritten: Long, totalBytes: Long) -> Unit)? = null
) : RequestBody() {

    private val totalLength: Long = sourceFile?.length() ?: sourceBytes?.size?.toLong() ?: -1L

    override fun contentType(): MediaType = contentType

    override fun contentLength(): Long = totalLength

    override fun isOneShot(): Boolean = false

    override fun writeTo(sink: BufferedSink) {
        val buffer = ByteArray(DEFAULT_CHUNK_SIZE)
        var written = 0L
        var lastReportedPercent = -1

        val report: (Boolean) -> Unit = { force ->
            val cb = onProgress
            if (cb != null && totalLength > 0L) {
                val pct = ((written * 100L) / totalLength).toInt().coerceIn(0, 100)
                if (force || pct == 100 || pct - lastReportedPercent >= 2) {
                    lastReportedPercent = pct
                    cb(written, totalLength)
                }
            }
        }

        if (sourceFile != null) {
            FileInputStream(sourceFile).use { input ->
                while (true) {
                    val read = input.read(buffer)
                    if (read == -1) break
                    sink.write(buffer, 0, read)
                    written += read
                    report(false)
                }
            }
        } else if (sourceBytes != null) {
            var offset = 0
            while (offset < sourceBytes.size) {
                val chunkSize = minOf(DEFAULT_CHUNK_SIZE, sourceBytes.size - offset)
                sink.write(sourceBytes, offset, chunkSize)
                offset += chunkSize
                written += chunkSize
                report(false)
            }
        }
        report(true)
    }

    companion object {
        private const val DEFAULT_CHUNK_SIZE = 8 * 1024
    }
}

class ImageUploadRepository(
    private val context: Context? = null,
    private val httpClient: OkHttpClient = defaultHttpClient,
    private val endpointUrl: String = ImageUploadConfig.IMGBB_UPLOAD_ENDPOINT,
    private val apiKeyProvider: (Context?) -> String = { ImageUploadConfig.getApiKey(it) },
    private val connectivityChecker: () -> Boolean = { NetworkConnectivityManager.isConnected() },
    private val imageCompressor: (Context, Uri) -> CompressedImagePayload? = { ctx, uri -> compressImageUri(ctx, uri) },
    private val delayFn: suspend (Long) -> Unit = { delay(it) },
    private val maxRetries: Int = DEFAULT_MAX_RETRIES
) {

    companion object {
        private const val TAG = "ImageUploadRepo"

        const val MAX_IMAGE_DIMENSION = 1600
        const val DEFAULT_JPEG_QUALITY = 84
        const val TARGET_MAX_BYTES = 1_500_000L
        const val HARD_SOFT_MAX_BYTES = 2_500_000L
        const val DEFAULT_MAX_RETRIES = 2
        private const val BASE_RETRY_DELAY_MS = 1_000L
        private const val MAX_RETRY_AFTER_MS = 5_000L
        private val JPEG_MEDIA_TYPE = "image/jpeg".toMediaType()

        internal val defaultHttpClient: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .writeTimeout(30, TimeUnit.SECONDS)
                .readTimeout(30, TimeUnit.SECONDS)
                .callTimeout(45, TimeUnit.SECONDS)
                .retryOnConnectionFailure(false)
                .build()
        }

        internal fun redactSecrets(text: String?, apiKey: String): String {
            if (text.isNullOrEmpty()) return ""
            var safe = text
            if (apiKey.isNotEmpty()) {
                safe = safe.replace(apiKey, "[REDACTED]")
            }
            return safe.replace(Regex("([?&]key=)[^&\\s]+", RegexOption.IGNORE_CASE), "$1[REDACTED]")
        }

        internal fun isValidHttpImageUrl(raw: String?): Boolean {
            if (raw.isNullOrBlank()) return false
            val trimmed = raw.trim()
            if (!trimmed.startsWith("https://", ignoreCase = true) &&
                !trimmed.startsWith("http://", ignoreCase = true)
            ) {
                return false
            }
            if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return false
            return try {
                val parsed = URI(trimmed)
                val scheme = parsed.scheme?.lowercase()
                (scheme == "https" || scheme == "http") &&
                    !parsed.host.isNullOrBlank() &&
                    parsed.host.contains('.')
            } catch (_: Exception) {
                false
            }
        }

        internal fun isRetryableHttpCode(code: Int): Boolean {
            return code == 408 || code == 429 || code == 500 || code == 502 || code == 503 || code == 504
        }

        internal fun isRetryableException(throwable: Throwable): Boolean {
            if (throwable is CancellationException) return false
            if (throwable is SSLException) return false
            return throwable is SocketTimeoutException ||
                throwable is InterruptedIOException ||
                throwable is ConnectException ||
                throwable is UnknownHostException ||
                throwable is EOFException ||
                throwable is IOException
        }

        internal fun calculateRetryDelayMs(attemptIndex: Int, retryAfterHeader: String? = null): Long {
            val headerSeconds = retryAfterHeader?.trim()?.toLongOrNull()
            if (headerSeconds != null && headerSeconds > 0L) {
                return (headerSeconds * 1000L).coerceIn(500L, MAX_RETRY_AFTER_MS)
            }
            return when (attemptIndex) {
                0 -> BASE_RETRY_DELAY_MS
                1 -> 2_500L
                else -> 4_000L
            }
        }

        internal fun calculateInSampleSize(rawWidth: Int, rawHeight: Int, maxDimension: Int = MAX_IMAGE_DIMENSION): Int {
            if (rawWidth <= 0 || rawHeight <= 0 || maxDimension <= 0) return 1
            var sampleSize = 1
            val maxSide = maxOf(rawWidth, rawHeight)
            while (maxSide / (sampleSize * 2) >= maxDimension) {
                sampleSize *= 2
            }
            return sampleSize
        }

        internal fun calculateTargetDimensions(width: Int, height: Int, maxDimension: Int = MAX_IMAGE_DIMENSION): Pair<Int, Int> {
            if (width <= 0 || height <= 0) return 1 to 1
            val largestEdge = maxOf(width, height)
            if (largestEdge <= maxDimension) {
                return width to height
            }
            val scale = maxDimension.toFloat() / largestEdge.toFloat()
            val targetWidth = (width * scale).toInt().coerceAtLeast(1)
            val targetHeight = (height * scale).toInt().coerceAtLeast(1)
            return targetWidth to targetHeight
        }

        fun parseImgbbAssets(responseBody: String, slotIndex: Int = 0): Result<ImgbbUploadAssets> {
            if (responseBody.isBlank()) {
                return Result.failure(Exception("Empty response received from photo upload service."))
            }
            val json = try {
                JSONObject(responseBody)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to parse ImgBB JSON for slot ${slotIndex + 1} (length=${responseBody.length}): ${e.javaClass.simpleName}")
                return Result.failure(Exception("Invalid response format from photo upload service."))
            }

            // Require explicit success == true (never treat status==200 alone as success)
            val isSuccess = json.optBoolean("success", false)
            if (isSuccess) {
                val dataObj = json.optJSONObject("data")
                val directUrl = dataObj?.optString("url", "")?.trim().orEmpty()
                val displayUrl = dataObj?.optString("display_url", "")?.trim().orEmpty()
                val imageUrl = dataObj?.optJSONObject("image")?.optString("url", "")?.trim().orEmpty()
                val thumbUrl = dataObj?.optJSONObject("thumb")?.optString("url", "")?.trim().orEmpty()
                val mediumUrl = dataObj?.optJSONObject("medium")?.optString("url", "")?.trim().orEmpty()

                val finalUrl = when {
                    isValidHttpImageUrl(directUrl) -> directUrl
                    isValidHttpImageUrl(displayUrl) -> displayUrl
                    isValidHttpImageUrl(imageUrl) -> imageUrl
                    else -> ""
                }

                if (finalUrl.isNotBlank()) {
                    Log.d(
                        TAG,
                        "Photo slot ${slotIndex + 1} uploaded to ImgBB (hasThumb=${isValidHttpImageUrl(thumbUrl)}, hasMedium=${isValidHttpImageUrl(mediumUrl)})"
                    )
                    return Result.success(
                        ImgbbUploadAssets(
                            url = finalUrl,
                            thumbUrl = thumbUrl.takeIf { isValidHttpImageUrl(it) }.orEmpty(),
                            mediumUrl = mediumUrl.takeIf { isValidHttpImageUrl(it) }.orEmpty(),
                            displayUrl = displayUrl.takeIf { isValidHttpImageUrl(it) }.orEmpty()
                        )
                    )
                }

                Log.e(TAG, "ImgBB reported success=true without a valid image URL for slot ${slotIndex + 1}.")
                return Result.failure(Exception("Photo upload service did not return a valid image URL. Please tap Retry."))
            }

            val failReason = try {
                val err = json.optJSONObject("error")
                val msg = err?.optString("message", "")?.trim().orEmpty()
                if (msg.isNotEmpty()) msg else "Photo upload failed. Please try again."
            } catch (_: Exception) {
                "Photo upload could not be verified. Please try again."
            }

            Log.e(TAG, "ImgBB returned failure for slot ${slotIndex + 1}: $failReason")
            return Result.failure(Exception(failReason))
        }

        fun parseImgbbResponse(responseBody: String, slotIndex: Int = 0): Result<String> {
            return parseImgbbAssets(responseBody, slotIndex).map { it.url }
        }

        /**
         * Reads image dimensions, EXIF orientation, and sampled bitmap from streams
         * without loading the entire multi-MB raw image into RAM at once.
         * Produces a crisp JPEG capped at ~1600px (aspect ratio preserved) at quality ~84%.
         */
        fun compressImageUri(context: Context, uri: Uri, outputFile: File? = null): CompressedImagePayload? {
            return try {
                val openStream: () -> InputStream? = {
                    if (uri.scheme == "file") {
                        val path = uri.path
                        if (!path.isNullOrBlank()) FileInputStream(File(path)) else null
                    } else {
                        context.contentResolver.openInputStream(uri)
                    }
                }

                // Pass 1: Read EXIF orientation from header bytes (no full file buffering)
                val orientation = try {
                    openStream()?.use { stream ->
                        val exif = ExifInterface(stream)
                        exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
                    } ?: ExifInterface.ORIENTATION_NORMAL
                } catch (_: Exception) {
                    ExifInterface.ORIENTATION_NORMAL
                }

                val rotationDegrees = when (orientation) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270
                    else -> 0
                }

                // Pass 2: Read bounds only
                val boundsOptions = BitmapFactory.Options().apply {
                    inJustDecodeBounds = true
                }
                val boundsRead = openStream()?.use { stream ->
                    BitmapFactory.decodeStream(stream, null, boundsOptions)
                    true
                } ?: false
                if (!boundsRead || boundsOptions.outWidth <= 0 || boundsOptions.outHeight <= 0) {
                    return null
                }

                // Pass 3: Sampled decode directly from stream
                var sampleSize = calculateInSampleSize(boundsOptions.outWidth, boundsOptions.outHeight, MAX_IMAGE_DIMENSION)
                var decodedBitmap: Bitmap? = null
                var decodeAttempts = 0
                while (decodedBitmap == null && decodeAttempts < 3) {
                    val preferredConfig = if (decodeAttempts == 0) Bitmap.Config.ARGB_8888 else Bitmap.Config.RGB_565
                    val decodeOptions = BitmapFactory.Options().apply {
                        inSampleSize = sampleSize
                        inPreferredConfig = preferredConfig
                    }
                    decodedBitmap = try {
                        openStream()?.use { stream ->
                            BitmapFactory.decodeStream(stream, null, decodeOptions)
                        }
                    } catch (oom: OutOfMemoryError) {
                        Log.w(TAG, "OOM decoding image at sampleSize=$sampleSize, backing off.")
                        sampleSize *= 2
                        null
                    }
                    decodeAttempts++
                }
                val sourceBitmap = decodedBitmap ?: return null

                // Apply EXIF rotation if needed
                val orientedBitmap = if (rotationDegrees != 0) {
                    val matrix = Matrix().apply { postRotate(rotationDegrees.toFloat()) }
                    val rotated = try {
                        Bitmap.createBitmap(
                            sourceBitmap, 0, 0,
                            sourceBitmap.width, sourceBitmap.height,
                            matrix, true
                        )
                    } catch (oom: OutOfMemoryError) {
                        sourceBitmap
                    }
                    if (rotated != sourceBitmap) {
                        sourceBitmap.recycle()
                    }
                    rotated
                } else {
                    sourceBitmap
                }

                // Exact proportional resize so the longest side never exceeds MAX_IMAGE_DIMENSION (1600px)
                val (targetW, targetH) = calculateTargetDimensions(orientedBitmap.width, orientedBitmap.height, MAX_IMAGE_DIMENSION)
                val finalBitmap = if (targetW != orientedBitmap.width || targetH != orientedBitmap.height) {
                    val scaled = try {
                        Bitmap.createScaledBitmap(orientedBitmap, targetW, targetH, true)
                    } catch (oom: OutOfMemoryError) {
                        orientedBitmap
                    }
                    if (scaled != orientedBitmap) {
                        orientedBitmap.recycle()
                    }
                    scaled
                } else {
                    orientedBitmap
                }

                // Compress to crisp JPEG at quality 84; gently step down only if unusually large
                val outW = finalBitmap.width
                val outH = finalBitmap.height
                var quality = DEFAULT_JPEG_QUALITY
                val baos = ByteArrayOutputStream(128 * 1024)
                finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                var bytes = baos.toByteArray()

                while (bytes.size > TARGET_MAX_BYTES && quality > 80) {
                    quality -= 2
                    baos.reset()
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                    bytes = baos.toByteArray()
                }
                // Only drop below 80% for extremely dense files > 2.5 MB
                while (bytes.size > HARD_SOFT_MAX_BYTES && quality > 72) {
                    quality -= 4
                    baos.reset()
                    finalBitmap.compress(Bitmap.CompressFormat.JPEG, quality, baos)
                    bytes = baos.toByteArray()
                }

                finalBitmap.recycle()

                if (outputFile != null) {
                    outputFile.parentFile?.mkdirs()
                    FileOutputStream(outputFile).use { fos ->
                        fos.write(bytes)
                        fos.flush()
                    }
                    Log.d(TAG, "Compressed photo to file ${outW}x${outH} q=$quality size=${bytes.size / 1024}KB")
                    CompressedImagePayload(file = outputFile, width = outW, height = outH, quality = quality)
                } else {
                    Log.d(TAG, "Compressed photo ${outW}x${outH} q=$quality size=${bytes.size / 1024}KB")
                    CompressedImagePayload(bytes = bytes, width = outW, height = outH, quality = quality)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Error processing and compressing image: ${e.javaClass.simpleName}")
                null
            }
        }
    }

    private suspend fun executeCallCancellable(call: Call): Response =
        suspendCancellableCoroutine { continuation ->
            continuation.invokeOnCancellation {
                try {
                    call.cancel()
                } catch (_: Exception) {
                }
            }
            call.enqueue(object : Callback {
                override fun onFailure(call: Call, e: IOException) {
                    if (!continuation.isCancelled) {
                        continuation.resumeWithException(e)
                    }
                }

                override fun onResponse(call: Call, response: Response) {
                    if (continuation.isCancelled) {
                        response.close()
                    } else {
                        continuation.resume(response)
                    }
                }
            })
        }

    /**
     * Tests connectivity to the official ImgBB API and verifies API key presence safely.
     */
    suspend fun testHealth(appContext: Context): ServerHealthResult = withContext(Dispatchers.IO) {
        if (!connectivityChecker()) {
            return@withContext ServerHealthResult(
                isReachable = false,
                message = "No internet connection. Please connect to the internet and try again."
            )
        }

        val apiKey = apiKeyProvider(appContext)
        if (apiKey.isBlank()) {
            return@withContext ServerHealthResult(
                isReachable = true,
                statusCode = 0,
                isHealthy = false,
                message = "Photo upload service is not currently available."
            )
        }

        val baseHttpUrl = endpointUrl.toHttpUrlOrNull()
            ?: return@withContext ServerHealthResult(
                isReachable = false,
                message = "Invalid photo upload endpoint configuration."
            )

        try {
            val requestUrl = baseHttpUrl.newBuilder()
                .addQueryParameter("key", apiKey)
                .build()
            val testRequest = Request.Builder()
                .url(requestUrl)
                .head()
                .build()

            executeCallCancellable(httpClient.newCall(testRequest)).use { response ->
                val code = response.code
                if (response.isSuccessful || code == 400 || code == 405) {
                    ServerHealthResult(
                        isReachable = true,
                        statusCode = code,
                        isHealthy = true,
                        message = "Photo upload service is reachable."
                    )
                } else {
                    ServerHealthResult(
                        isReachable = true,
                        statusCode = code,
                        isHealthy = false,
                        message = "Photo upload service returned an unexpected status (HTTP $code)."
                    )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            ServerHealthResult(
                isReachable = false,
                message = "Unable to connect to the photo upload service."
            )
        }
    }

    /**
     * Uploads a single compressed image directly to the official ImgBB API endpoint using
     * multipart/form-data (binary JPEG, NO Base64), streaming byte-level progress, bounded timeouts,
     * and limited exponential-backoff retries for transient failures (network, HTTP 408/429/5xx).
     */
    suspend fun uploadProfilePhoto(
        appContext: Context,
        uri: Uri,
        userId: String = "",
        slotIndex: Int = 0,
        onProgress: ((percent: Int) -> Unit)? = null,
        onRetrying: ((attempt: Int, maxAttempts: Int) -> Unit)? = null
    ): Result<String> = withContext(Dispatchers.IO) {
        if (!connectivityChecker()) {
            return@withContext Result.failure(
                NoInternetException("No internet connection. Please connect to the internet and try again.")
            )
        }

        val apiKey = apiKeyProvider(appContext)
        if (apiKey.isBlank()) {
            Log.e(TAG, "Photo upload aborted: internal upload configuration missing (BuildConfig/override empty).")
            return@withContext Result.failure(
                Exception("Photo upload service is temporarily unavailable. Please try again later.")
            )
        }

        val baseHttpUrl = endpointUrl.toHttpUrlOrNull()
            ?: return@withContext Result.failure(
                Exception("Photo upload service configuration is invalid. Please try again later.")
            )

        onProgress?.invoke(15)

        // Reuse already-compressed JPEG bytes or compress URI directly from stream (never Base64)
        val payload = imageCompressor(appContext, uri)
            ?: return@withContext Result.failure(Exception("Could not read or process image file. Please select a different photo."))

        val payloadSize = payload.sizeBytes
        if (payloadSize <= 0L) {
            return@withContext Result.failure(Exception("Selected image file is empty. Please choose a different photo."))
        }

        onProgress?.invoke(25)

        val safeUser = userId.ifEmpty { "user" }.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        val fileName = "bondly_${safeUser}_slot${slotIndex + 1}_${System.currentTimeMillis()}.jpg"
        val photoName = "bondly_${safeUser}_slot${slotIndex + 1}"
        val uploadUrl = baseHttpUrl.newBuilder()
            .addQueryParameter("key", apiKey)
            .build()

        val totalAttempts = 1 + maxRetries.coerceAtLeast(0)
        var lastFailure: Throwable = Exception("Photo upload failed. Please tap Retry.")

        for (attempt in 0 until totalAttempts) {
            if (!connectivityChecker()) {
                return@withContext Result.failure(
                    NoInternetException("Internet connection lost during upload. Please reconnect and tap Retry.")
                )
            }

            if (attempt > 0) {
                onRetrying?.invoke(attempt + 1, totalAttempts)
                onProgress?.invoke(25)
            }

            val imagePartBody = ProgressRequestBody(
                contentType = JPEG_MEDIA_TYPE,
                sourceFile = payload.file,
                sourceBytes = payload.bytes,
                onProgress = { written, total ->
                    if (total > 0L) {
                        val mapped = (25 + ((written * 58L) / total)).toInt().coerceIn(25, 83)
                        onProgress?.invoke(mapped)
                    }
                }
            )

            val multipartBody = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("key", apiKey)
                .addFormDataPart("image", fileName, imagePartBody)
                .addFormDataPart("name", photoName)
                .build()

            val request = Request.Builder()
                .url(uploadUrl)
                .post(multipartBody)
                .build()

            Log.d(
                TAG,
                "Uploading photo slot ${slotIndex + 1} (attempt ${attempt + 1}/$totalAttempts, ${payloadSize / 1024}KB)..."
            )

            var shouldRetry = false
            var retryAfterHeader: String? = null

            try {
                executeCallCancellable(httpClient.newCall(request)).use { response ->
                    val code = response.code
                    retryAfterHeader = response.header("Retry-After")
                    val bodyString = response.body?.string().orEmpty()
                    Log.d(TAG, "Photo upload slot ${slotIndex + 1} HTTP $code (attempt ${attempt + 1}/$totalAttempts)")

                    if (!response.isSuccessful) {
                        val apiErrMsg = try {
                            JSONObject(bodyString).optJSONObject("error")?.optString("message", "")?.trim().orEmpty()
                        } catch (_: Exception) {
                            ""
                        }
                        val safeApiMsg = redactSecrets(apiErrMsg, apiKey)
                        val diagnosticMsg = when (code) {
                            400 -> if (safeApiMsg.isNotEmpty() && !safeApiMsg.contains("key", ignoreCase = true)) {
                                safeApiMsg
                            } else if (safeApiMsg.contains("key", ignoreCase = true)) {
                                "Photo upload service is temporarily unavailable. Please try again later."
                            } else {
                                "Could not process this photo. Please choose a different image and try again."
                            }
                            401, 403 -> "Photo upload service is temporarily unavailable. Please try again later."
                            413 -> "The selected image is too large. Please choose a smaller photo."
                            408 -> "Photo upload timed out. Please check your internet connection and tap Retry."
                            429 -> "Too many uploads right now. Please wait a moment and tap Retry."
                            500, 502, 503, 504 -> "Photo upload service is temporarily unavailable. Please tap Retry."
                            else -> "Photo upload failed (HTTP $code). Please tap Retry."
                        }
                        Log.e(TAG, "Upload failed for slot ${slotIndex + 1} [HTTP $code]: $diagnosticMsg")
                        lastFailure = Exception(diagnosticMsg)
                        shouldRetry = isRetryableHttpCode(code) && attempt < totalAttempts - 1
                    } else {
                        val parseResult = parseImgbbResponse(bodyString, slotIndex)
                        if (parseResult.isSuccess) {
                            onProgress?.invoke(84)
                            return@withContext parseResult
                        }
                        val rawErr = redactSecrets(parseResult.exceptionOrNull()?.message, apiKey)
                        return@withContext Result.failure(
                            Exception(rawErr.ifBlank { "Photo upload could not be verified. Please tap Retry." })
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val safeSimple = e.javaClass.simpleName
                Log.e(TAG, "Upload exception for slot ${slotIndex + 1} (attempt ${attempt + 1}/$totalAttempts): $safeSimple")
                val friendlyMsg = when (e) {
                    is UnknownHostException ->
                        "Unable to reach photo upload server. Please check your internet connection and tap Retry."
                    is ConnectException ->
                        "Could not connect to photo upload server. Please check your internet connection and tap Retry."
                    is SocketTimeoutException, is InterruptedIOException ->
                        "Photo upload timed out on a slow connection. Please check your internet and tap Retry."
                    is SSLException ->
                        "Secure connection to the photo upload server could not be established."
                    else ->
                        redactSecrets(e.localizedMessage, apiKey)
                            .takeIf { it.isNotBlank() }
                            ?: "Upload interrupted ($safeSimple). Please tap Retry."
                }
                lastFailure = Exception(friendlyMsg)
                shouldRetry = isRetryableException(e) && attempt < totalAttempts - 1
            }

            if (shouldRetry) {
                val waitMs = calculateRetryDelayMs(attempt, retryAfterHeader)
                Log.d(TAG, "Retrying photo slot ${slotIndex + 1} in ${waitMs}ms...")
                delayFn(waitMs)
            } else {
                break
            }
        }

        Result.failure(lastFailure)
    }
}
