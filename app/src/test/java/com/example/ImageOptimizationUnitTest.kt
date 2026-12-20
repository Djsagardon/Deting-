package com.example

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import coil.Coil
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.size.Precision
import coil.size.Scale
import com.example.data.repository.ImageUploadRepository
import com.example.util.BondlyImageCache
import com.example.util.BondlyImageTier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.system.measureNanoTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ImageOptimizationUnitTest {

    @Test
    fun diskCacheKey_isStable_normalized_andSharedAcrossTiers() {
        val urlA = "https://i.ibb.co/abc123/portrait.jpg"
        val urlB = "HTTPS://I.IBB.CO/abc123/portrait.jpg"

        val keyA = BondlyImageCache.buildDiskCacheKey(urlA)
        val keyB = BondlyImageCache.buildDiskCacheKey(urlB)

        assertEquals(keyA, keyB)
        assertTrue(keyA.startsWith("bondly_disk_"))
        assertTrue(keyA.matches(Regex("^[a-z0-9_]+$")))

        // Disk key does NOT depend on tier, so full-screen viewer reuses downloaded file
        val reqThumb = BondlyImageCache.buildRequest(
            ApplicationProvider.getApplicationContext(),
            urlA,
            BondlyImageTier.CARD_THUMB
        )
        val reqFull = BondlyImageCache.buildRequest(
            ApplicationProvider.getApplicationContext(),
            urlA,
            BondlyImageTier.FULL_SCREEN
        )
        assertEquals(reqThumb.diskCacheKey, reqFull.diskCacheKey)
    }

    @Test
    fun memoryCacheKeys_areDistinctPerTier_andDeterministic() {
        val url = "https://i.ibb.co/xyz789/profile.jpg"
        val keys = BondlyImageTier.entries.map { BondlyImageCache.buildMemoryCacheKey(url, it) }

        assertEquals("Each resolution tier must have its own memory cache key", keys.size, keys.toSet().size)
        assertEquals(
            BondlyImageCache.buildMemoryCacheKey(url, BondlyImageTier.AVATAR_SMALL),
            BondlyImageCache.buildMemoryCacheKey(url, BondlyImageTier.AVATAR_SMALL)
        )
    }

    @Test
    fun sha256Short_producesSafeFixedLengthHex() {
        val digest1 = BondlyImageCache.sha256Short("https://i.ibb.co/sample/photo.jpg")
        val digest2 = BondlyImageCache.sha256Short("https://i.ibb.co/sample/photo.jpg")
        val digest3 = BondlyImageCache.sha256Short("https://i.ibb.co/sample/other.jpg")

        assertEquals(24, digest1.length)
        assertTrue(digest1.matches(Regex("^[0-9a-f]{24}$")))
        assertEquals(digest1, digest2)
        assertNotEquals(digest1, digest3)
    }

    @Test
    fun buildRequest_appliesTierSizing_rgb565_andRetryCachePolicy() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val remoteUrl = "https://i.ibb.co/sample/avatar.jpg"

        val avatarReq = BondlyImageCache.buildRequest(context, remoteUrl, BondlyImageTier.AVATAR_SMALL)
        assertTrue(avatarReq.allowRgb565)
        assertEquals(Precision.INEXACT, avatarReq.precision)
        assertEquals(Scale.FILL, avatarReq.scale)
        assertEquals(CachePolicy.ENABLED, avatarReq.memoryCachePolicy)
        assertEquals(CachePolicy.ENABLED, avatarReq.diskCachePolicy)

        val heroReq = BondlyImageCache.buildRequest(context, remoteUrl, BondlyImageTier.PROFILE_HERO)
        assertFalse(heroReq.allowRgb565)
        assertEquals(CachePolicy.ENABLED, heroReq.diskCachePolicy)

        val retryReq = BondlyImageCache.buildRequest(context, remoteUrl, BondlyImageTier.PROFILE_HERO, cacheVersion = 1)
        assertEquals(CachePolicy.WRITE_ONLY, retryReq.memoryCachePolicy)
        assertEquals(CachePolicy.WRITE_ONLY, retryReq.diskCachePolicy)
        assertEquals(heroReq.diskCacheKey, retryReq.diskCacheKey)

        val localReq = BondlyImageCache.buildRequest(context, "content://media/picker/123", BondlyImageTier.CARD_THUMB)
        assertEquals(CachePolicy.DISABLED, localReq.diskCachePolicy)
    }

    @Test
    fun buildRequest_fullScreenPreservesOriginalResolutionAndFitScale() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fullReq = BondlyImageCache.buildRequest(
            context,
            "https://i.ibb.co/sample/full.jpg",
            BondlyImageTier.FULL_SCREEN
        )
        assertEquals(Precision.EXACT, fullReq.precision)
        assertEquals(Scale.FIT, fullReq.scale)
        assertFalse(fullReq.allowRgb565)
    }

    @Test
    fun buildImageLoader_configuresMemoryAndDiskCache_andInvalidationClearsEntries() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val imageLoader = BondlyImageCache.buildImageLoader(context)
        Coil.setImageLoader(imageLoader)

        val memCache = imageLoader.memoryCache
        val diskCache = imageLoader.diskCache
        assertNotNull(memCache)
        assertNotNull(diskCache)
        assertEquals(File(context.cacheDir, "bondly_image_cache").absolutePath, diskCache!!.directory.toFile().absolutePath)
        assertEquals(150L * 1024L * 1024L, diskCache.maxSize)

        val url = "https://i.ibb.co/invalidate/photo.jpg"
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.RGB_565)
        val avatarKey = MemoryCache.Key(BondlyImageCache.buildMemoryCacheKey(url, BondlyImageTier.AVATAR_SMALL))
        val heroKey = MemoryCache.Key(BondlyImageCache.buildMemoryCacheKey(url, BondlyImageTier.PROFILE_HERO))

        memCache!![avatarKey] = MemoryCache.Value(bitmap)
        memCache[heroKey] = MemoryCache.Value(bitmap)

        // Repeated lookup hits memory cache immediately
        val hitNanos = measureNanoTime {
            repeat(1000) {
                assertNotNull(memCache[avatarKey])
            }
        }
        println("BENCHMARK (JVM/Robolectric in-memory cache hit): 1000 lookups in ${hitNanos / 1_000} us")

        // Invalidate URL -> clears entries across ALL tiers
        BondlyImageCache.invalidateUrl(context, url)
        assertNull(memCache[avatarKey])
        assertNull(memCache[heroKey])

        // Blank/null invalidation is a safe no-op
        BondlyImageCache.invalidateUrl(context, null)
        BondlyImageCache.invalidateUrl(context, "   ")
    }

    @Test
    fun parseImgbbAssets_extractsGenuineThumbMediumAndDisplayUrls() {
        val json = """
            {
                "data": {
                    "url": "https://i.ibb.co/abc/full.jpg",
                    "display_url": "https://i.ibb.co/abc/display.jpg",
                    "thumb": { "url": "https://i.ibb.co/abc/thumb.jpg" },
                    "medium": { "url": "https://i.ibb.co/abc/medium.jpg" }
                },
                "success": true,
                "status": 200
            }
        """.trimIndent()

        val assetsResult = ImageUploadRepository.parseImgbbAssets(json, slotIndex = 0)
        assertTrue(assetsResult.isSuccess)
        val assets = assetsResult.getOrThrow()
        assertEquals("https://i.ibb.co/abc/full.jpg", assets.url)
        assertEquals("https://i.ibb.co/abc/display.jpg", assets.displayUrl)
        assertEquals("https://i.ibb.co/abc/thumb.jpg", assets.thumbUrl)
        assertEquals("https://i.ibb.co/abc/medium.jpg", assets.mediumUrl)
        assertEquals("https://i.ibb.co/abc/medium.jpg", assets.preferredThumbnailUrl)

        // Existing parseImgbbResponse stays backward-compatible
        val urlResult = ImageUploadRepository.parseImgbbResponse(json, slotIndex = 0)
        assertEquals("https://i.ibb.co/abc/full.jpg", urlResult.getOrNull())
    }

    @Test
    fun parseImgbbAssets_handlesMissingOptionalVariantsGracefully() {
        val minimalJson = """
            {
                "data": {
                    "url": "https://i.ibb.co/min/only.jpg"
                },
                "success": true,
                "status": 200
            }
        """.trimIndent()

        val assets = ImageUploadRepository.parseImgbbAssets(minimalJson, slotIndex = 2).getOrThrow()
        assertEquals("https://i.ibb.co/min/only.jpg", assets.url)
        assertEquals("", assets.thumbUrl)
        assertEquals("", assets.mediumUrl)
        assertEquals("https://i.ibb.co/min/only.jpg", assets.preferredThumbnailUrl)
    }

    @Test
    fun parseImgbbAssets_rejectsInvalidJsonAndApiErrors() {
        assertTrue(ImageUploadRepository.parseImgbbAssets("not json").isFailure)

        val errJson = """
            {
                "success": false,
                "status": 400,
                "error": { "message": "Invalid image data" }
            }
        """.trimIndent()
        val failure = ImageUploadRepository.parseImgbbAssets(errJson)
        assertTrue(failure.isFailure)
        assertTrue(failure.exceptionOrNull()?.message?.contains("Invalid image data") == true)
    }

    @Test
    fun cacheKeyGeneration_throughputBenchmark() {
        val urls = (0 until 100).map { "https://i.ibb.co/user$it/photo_$it.jpg" }
        val elapsedNanos = measureNanoTime {
            for (u in urls) {
                BondlyImageCache.buildDiskCacheKey(u)
                BondlyImageCache.buildMemoryCacheKey(u, BondlyImageTier.PROFILE_HERO)
            }
        }
        val elapsedMs = elapsedNanos / 1_000_000.0
        println("BENCHMARK (JVM/Robolectric key gen): 200 SHA-256 keys generated in ${String.format("%.2f", elapsedMs)} ms")
        assertTrue(elapsedMs < 500.0)
    }
}
