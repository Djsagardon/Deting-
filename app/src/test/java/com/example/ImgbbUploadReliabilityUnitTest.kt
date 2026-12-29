package com.example

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import com.example.data.repository.CompressedImagePayload
import com.example.data.repository.ImageUploadConfig
import com.example.data.repository.ImageUploadRepository
import com.example.data.upload.PhotoSlotState
import com.example.data.upload.ProfilePhotoUploadManager
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream
import java.net.InetSocketAddress
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImgbbUploadReliabilityUnitTest {

    private fun testContext(): Context = RuntimeEnvironment.getApplication()

    private suspend fun withLocalServer(handler: (com.sun.net.httpserver.HttpExchange) -> Unit, block: suspend (String) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val executor = java.util.concurrent.Executors.newCachedThreadPool()
        server.executor = executor
        server.createContext("/1/upload") { exchange ->
            handler(exchange)
        }
        server.start()
        try {
            val port = server.address.port
            block("http://127.0.0.1:$port/1/upload")
        } finally {
            server.stop(0)
            executor.shutdownNow()
        }
    }

    private fun fakePayload(): CompressedImagePayload {
        // Minimal valid JPEG header bytes for multipart testing (not Base64)
        val jpegBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte()) +
            ByteArray(1024) { (it % 251).toByte() } +
            byteArrayOf(0xFF.toByte(), 0xD9.toByte())
        return CompressedImagePayload(bytes = jpegBytes, width = 800, height = 600, quality = 84)
    }

    @Test
    fun `calculateTargetDimensions preserves aspect ratio and caps longest edge at 1600px`() {
        val (w1, h1) = ImageUploadRepository.calculateTargetDimensions(4000, 3000)
        assertEquals(1600, w1)
        assertEquals(1200, h1)

        val (w2, h2) = ImageUploadRepository.calculateTargetDimensions(1800, 3200)
        assertEquals(900, w2)
        assertEquals(1600, h2)

        val (w3, h3) = ImageUploadRepository.calculateTargetDimensions(1080, 1350)
        assertEquals(1080, w3)
        assertEquals(1350, h3)

        assertEquals(1, ImageUploadRepository.calculateInSampleSize(1200, 900, 1600))
        assertEquals(2, ImageUploadRepository.calculateInSampleSize(4000, 3000, 1600))
    }

    @Test
    fun `compressImageUri writes valid JPEG file under 1600px preserving aspect ratio`() {
        val ctx = testContext()
        val inputFile = File(ctx.cacheDir, "test_input_large.jpg")
        val outputFile = File(ctx.cacheDir, "test_output_compressed.jpg")
        try {
            val largeBmp = Bitmap.createBitmap(2400, 1600, Bitmap.Config.ARGB_8888)
            FileOutputStream(inputFile).use { fos ->
                largeBmp.compress(Bitmap.CompressFormat.JPEG, 95, fos)
            }
            largeBmp.recycle()

            val payload = ImageUploadRepository.compressImageUri(ctx, Uri.fromFile(inputFile), outputFile)
            assertNotNull("Expected non-null compressed payload", payload)
            assertTrue(outputFile.exists() && outputFile.length() > 0L)
            assertEquals(84, payload!!.quality)
            assertTrue("Longest edge should be <= 1600", maxOf(payload.width, payload.height) <= 1600)
        } finally {
            inputFile.delete()
            outputFile.delete()
        }
    }

    @Test
    fun `parseImgbbAssets strictly requires success true and valid http image URL`() {
        // Must reject success=false even if status==200
        val deceptiveFailure = """{"success":false,"status":200,"data":{"url":"https://i.ibb.co/fake/img.jpg"},"error":{"message":"Quota exceeded"}}"""
        val res1 = ImageUploadRepository.parseImgbbAssets(deceptiveFailure, 0)
        assertTrue(res1.isFailure)
        assertTrue(res1.exceptionOrNull()?.message?.contains("Quota exceeded") == true)

        // Must reject empty or invalid URLs
        val invalidUrlJson = """{"success":true,"status":200,"data":{"url":"not-a-valid-url"}}"""
        assertTrue(ImageUploadRepository.parseImgbbAssets(invalidUrlJson, 0).isFailure)

        val emptyUrlJson = """{"success":true,"status":200,"data":{"url":""}}"""
        assertTrue(ImageUploadRepository.parseImgbbAssets(emptyUrlJson, 0).isFailure)

        // Valid permanent URL passes
        val validJson = """{"success":true,"status":200,"data":{"url":"https://i.ibb.co/valid123/avatar.jpg"}}"""
        val ok = ImageUploadRepository.parseImgbbAssets(validJson, 0)
        assertTrue(ok.isSuccess)
        assertEquals("https://i.ibb.co/valid123/avatar.jpg", ok.getOrThrow().url)
    }

    @Test
    fun `sanitizeApiKey and redactSecrets never leak API keys`() {
        assertEquals("abc123456789", ImageUploadConfig.sanitizeApiKey("  \"abc123456789\"\n"))
        assertEquals("", ImageUploadConfig.sanitizeApiKey("PLACEHOLDER"))
        assertEquals("", ImageUploadConfig.sanitizeApiKey("   "))

        val rawErr = "POST https://api.imgbb.com/1/upload?key=secret_key_xyz failed with secret_key_xyz"
        val redacted = ImageUploadRepository.redactSecrets(rawErr, "secret_key_xyz")
        assertFalse(redacted.contains("secret_key_xyz"))
        assertTrue(redacted.contains("[REDACTED]"))
    }

    @Test
    fun `uploadProfilePhoto sends POST multipart form-data and emits real progress updates`() = runTest {
        var capturedMethod = ""
        var capturedContentType = ""
        var capturedQuery = ""
        var capturedHasImagePart = false

        withLocalServer(
            handler = { exchange ->
                capturedMethod = exchange.requestMethod
                capturedContentType = exchange.requestHeaders.getFirst("Content-Type").orEmpty()
                capturedQuery = exchange.requestURI.rawQuery.orEmpty()
                val reqBytes = exchange.requestBody.readBytes()
                val reqPreview = String(reqBytes, Charsets.ISO_8859_1)
                capturedHasImagePart = reqPreview.contains("name=\"image\"") &&
                    reqPreview.contains("Content-Type: image/jpeg") &&
                    !reqPreview.contains("data:image/")
                val ok = """{"success":true,"status":200,"data":{"url":"https://i.ibb.co/unit/ok.jpg"}}""".toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(200, ok.size.toLong())
                exchange.responseBody.use { it.write(ok) }
            }
        ) { url ->
            val progressEvents = mutableListOf<Int>()
            val repo = ImageUploadRepository(
                context = testContext(),
                endpointUrl = url,
                apiKeyProvider = { "test_api_key_12345" },
                connectivityChecker = { true },
                imageCompressor = { _, _ -> fakePayload() },
                delayFn = { }
            )
            val result = repo.uploadProfilePhoto(
                appContext = testContext(),
                uri = Uri.parse("content://media/picker/1.jpg"),
                userId = "u_test",
                slotIndex = 0,
                onProgress = { progressEvents.add(it) }
            )

            assertTrue("Expected success but got $result", result.isSuccess)
            assertEquals("https://i.ibb.co/unit/ok.jpg", result.getOrNull())
            assertEquals("POST", capturedMethod)
            assertTrue(capturedContentType.startsWith("multipart/form-data"))
            assertTrue(capturedQuery.contains("key=test_api_key_12345"))
            assertTrue("Expected binary JPEG multipart field", capturedHasImagePart)
            assertTrue("Expected real progress events >= 84", progressEvents.any { it >= 84 })
        }
    }

    @Test
    fun `uploadProfilePhoto retries transient HTTP 429 and 503 then succeeds`() = runTest {
        val attempts = AtomicInteger(0)
        val retryCallbacks = mutableListOf<Pair<Int, Int>>()

        withLocalServer(
            handler = { exchange ->
                val attempt = attempts.incrementAndGet()
                exchange.requestBody.readBytes()
                val (code, body) = when (attempt) {
                    1 -> 429 to """{"success":false,"error":{"message":"Rate limit"}}"""
                    2 -> 503 to """{"success":false,"error":{"message":"Temporarily unavailable"}}"""
                    else -> 200 to """{"success":true,"status":200,"data":{"url":"https://i.ibb.co/retried/ok.jpg"}}"""
                }
                val bytes = body.toByteArray()
                exchange.responseHeaders.add("Content-Type", "application/json")
                exchange.sendResponseHeaders(code, bytes.size.toLong())
                exchange.responseBody.use { it.write(bytes) }
            }
        ) { url ->
            val repo = ImageUploadRepository(
                context = testContext(),
                endpointUrl = url,
                apiKeyProvider = { "test_api_key_12345" },
                connectivityChecker = { true },
                imageCompressor = { _, _ -> fakePayload() },
                delayFn = { },
                maxRetries = 2
            )
            val result = repo.uploadProfilePhoto(
                appContext = testContext(),
                uri = Uri.parse("content://media/picker/2.jpg"),
                userId = "u_retry",
                slotIndex = 1,
                onRetrying = { a, m -> retryCallbacks.add(a to m) }
            )

            assertTrue(result.isSuccess)
            assertEquals("https://i.ibb.co/retried/ok.jpg", result.getOrNull())
            assertEquals(3, attempts.get())
            assertEquals(listOf(2 to 3, 3 to 3), retryCallbacks)
        }
    }

    @Test
    fun `uploadProfilePhoto does NOT retry permanent HTTP 400 or 403 errors`() = runTest {
        for (permCode in listOf(400, 401, 403, 413)) {
            val attempts = AtomicInteger(0)
            withLocalServer(
                handler = { exchange ->
                    attempts.incrementAndGet()
                    exchange.requestBody.readBytes()
                    val body = """{"success":false,"error":{"message":"Permanent error $permCode"}}""".toByteArray()
                    exchange.responseHeaders.add("Content-Type", "application/json")
                    exchange.sendResponseHeaders(permCode, body.size.toLong())
                    exchange.responseBody.use { it.write(body) }
                }
            ) { url ->
                val repo = ImageUploadRepository(
                    context = testContext(),
                    endpointUrl = url,
                    apiKeyProvider = { "test_api_key_12345" },
                    connectivityChecker = { true },
                    imageCompressor = { _, _ -> fakePayload() },
                    delayFn = { },
                    maxRetries = 2
                )
                val result = repo.uploadProfilePhoto(
                    appContext = testContext(),
                    uri = Uri.parse("content://media/picker/perm.jpg"),
                    userId = "u_perm",
                    slotIndex = 0
                )
                assertTrue("HTTP $permCode must fail", result.isFailure)
                assertEquals("HTTP $permCode must NOT be retried", 1, attempts.get())
            }
        }
    }

    @Test
    fun `uploadProfilePhoto stops cleanly on repeated timeout without infinite hang`() = runTest {
        val attempts = AtomicInteger(0)
        val fastTimeoutClient = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(150, TimeUnit.MILLISECONDS)
            .writeTimeout(1, TimeUnit.SECONDS)
            .callTimeout(300, TimeUnit.MILLISECONDS)
            .retryOnConnectionFailure(false)
            .build()

        withLocalServer(
            handler = { exchange ->
                attempts.incrementAndGet()
                try {
                    exchange.requestBody.readBytes()
                    Thread.sleep(600)
                } catch (_: Exception) {
                }
            }
        ) { url ->
            val repo = ImageUploadRepository(
                context = testContext(),
                httpClient = fastTimeoutClient,
                endpointUrl = url,
                apiKeyProvider = { "test_api_key_12345" },
                connectivityChecker = { true },
                imageCompressor = { _, _ -> fakePayload() },
                delayFn = { },
                maxRetries = 1
            )
            val result = repo.uploadProfilePhoto(
                appContext = testContext(),
                uri = Uri.parse("content://media/picker/slow.jpg"),
                userId = "u_timeout",
                slotIndex = 0
            )
            assertTrue(result.isFailure)
            assertEquals(2, attempts.get())
            assertTrue(
                "Expected timeout message, got: ${result.exceptionOrNull()?.message}",
                result.exceptionOrNull()?.message?.contains("timed out", ignoreCase = true) == true
            )
        }
    }

    @Test
    fun `ProfilePhotoUploadManager rejects invalid URL and marks slot Failed instead of Success`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val manager = ProfilePhotoUploadManager(
            persistToProfileImmediately = false,
            externalScope = backgroundScope,
            ioDispatcher = dispatcher,
            connectivityChecker = { true },
            customUploader = { _, _, _, _ -> Result.success("invalid-incomplete-url") }
        )

        manager.onSinglePhotoSelected(testContext(), 0, Uri.parse("content://media/picker/bad.jpg"), "u_bad")
        advanceUntilIdle()
        manager.awaitPendingUploads()

        assertTrue(manager.slots.value[0] is PhotoSlotState.Failed)
        assertEquals(0, manager.countSuccessful())
    }
}
