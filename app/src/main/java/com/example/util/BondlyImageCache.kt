package com.example.util

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import coil.Coil
import coil.ImageLoader
import coil.annotation.ExperimentalCoilApi
import coil.disk.DiskCache
import coil.memory.MemoryCache
import coil.request.CachePolicy
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import coil.size.Size
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.OkHttpClient
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Display resolution tiers used across Bondly so list avatars and preview cards
 * decode compact bitmaps instead of holding full-resolution photos in memory.
 */
enum class BondlyImageTier(
    val keyPrefix: String,
    val maxWidthPx: Int,
    val maxHeightPx: Int,
    val allowRgb565: Boolean,
    val precision: Precision,
    val scale: Scale
) {
    /** Small circular avatars (Matches, Notifications, Admin, Search, Call chips). */
    AVATAR_SMALL(
        keyPrefix = "av",
        maxWidthPx = 192,
        maxHeightPx = 192,
        allowRgb565 = true,
        precision = Precision.INEXACT,
        scale = Scale.FILL
    ),

    /** Medium preview thumbnails (Photo slots, onboarding grid, chat attachments). */
    CARD_THUMB(
        keyPrefix = "th",
        maxWidthPx = 480,
        maxHeightPx = 600,
        allowRgb565 = true,
        precision = Precision.INEXACT,
        scale = Scale.FILL
    ),

    /** Primary profile card / Discover / PublicProfile hero image. */
    PROFILE_HERO(
        keyPrefix = "hero",
        maxWidthPx = 960,
        maxHeightPx = 1280,
        allowRgb565 = false,
        precision = Precision.INEXACT,
        scale = Scale.FILL
    ),

    /** Full-screen pinch-to-zoom viewer (loads original high resolution). */
    FULL_SCREEN(
        keyPrefix = "full",
        maxWidthPx = 0,
        maxHeightPx = 0,
        allowRgb565 = false,
        precision = Precision.EXACT,
        scale = Scale.FIT
    )
}

/**
 * Centralized Coil image loader, cache-key manager, thumbnail preloader, and invalidation utility.
 *
 * NOTE on ImgBB URLs:
 * `i.ibb.co` direct URLs do NOT support invented dynamic query parameters (e.g. `?w=200`).
 * Instead, Bondly achieves fast rendering and low RAM usage by:
 * 1. Persistent OkHttp HTTP/2 disk caching (`image_cache`, 150 MB) + 25% heap memory caching
 * 2. Size-aware downsampling per [BondlyImageTier] (`RGB_565` for thumbnails/avatars)
 * 3. Smart pre-upload resizing & JPEG compression (max 1280 px, <= 600 KB target)
 * 4. Adaptive background preloading of only the next 1-3 thumbnails based on network quality
 */
object BondlyImageCache {

    private const val TAG = "BondlyImageCache"
    private const val DISK_CACHE_DIR_NAME = "bondly_image_cache"
    private const val DISK_CACHE_MAX_BYTES = 150L * 1024L * 1024L // 150 MB
    private const val MEMORY_CACHE_PERCENT = 0.25

    @Volatile
    private var sharedOkHttpClient: OkHttpClient? = null

    fun createOkHttpClient(): OkHttpClient {
        sharedOkHttpClient?.let { return it }
        return synchronized(this) {
            sharedOkHttpClient ?: OkHttpClient.Builder()
                .connectionPool(ConnectionPool(8, 5, TimeUnit.MINUTES))
                .dispatcher(
                    Dispatcher().apply {
                        maxRequests = 32
                        maxRequestsPerHost = 12
                    }
                )
                .connectTimeout(12, TimeUnit.SECONDS)
                .readTimeout(20, TimeUnit.SECONDS)
                .writeTimeout(15, TimeUnit.SECONDS)
                .retryOnConnectionFailure(true)
                .build()
                .also { sharedOkHttpClient = it }
        }
    }

    fun buildImageLoader(context: Context): ImageLoader {
        val appContext = context.applicationContext ?: context
        val cacheDir = File(appContext.cacheDir, DISK_CACHE_DIR_NAME)

        return ImageLoader.Builder(appContext)
            .okHttpClient(createOkHttpClient())
            .memoryCache {
                MemoryCache.Builder(appContext)
                    .maxSizePercent(MEMORY_CACHE_PERCENT)
                    .strongReferencesEnabled(true)
                    .weakReferencesEnabled(true)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(cacheDir)
                    .maxSizeBytes(DISK_CACHE_MAX_BYTES)
                    .build()
            }
            // ImgBB CDN headers can sometimes limit cache lifetime; reuse disk entries using stable URL keys.
            .respectCacheHeaders(false)
            .crossfade(180)
            .allowHardware(true)
            .bitmapConfig(Bitmap.Config.ARGB_8888)
            .build()
    }

    /**
     * Generates a stable, collision-resistant cache key for a given URL/URI and display tier.
     * Disk cache shares the raw source URL key across tiers so opening a full-screen viewer
     * reuses the already-downloaded file on disk instead of downloading it twice!
     */
    fun buildDiskCacheKey(model: String): String {
        val normalized = normalizeUrlKey(model)
        return "bondly_disk_${sha256Short(normalized)}"
    }

    /**
     * Memory cache keys include the resolution tier so decoded small thumbnails never
     * overwrite or wastefully collide with hero/full-screen bitmaps.
     */
    fun buildMemoryCacheKey(model: String, tier: BondlyImageTier): String {
        val normalized = normalizeUrlKey(model)
        return "bondly_mem_${tier.keyPrefix}_${sha256Short(normalized)}"
    }

    fun normalizeUrlKey(model: String): String {
        val trimmed = model.trim()
        if (trimmed.isEmpty()) return ""
        return try {
            val uri = Uri.parse(trimmed)
            val scheme = uri.scheme?.lowercase().orEmpty()
            val host = uri.host?.lowercase().orEmpty()
            val path = uri.path.orEmpty()
            val query = uri.query?.takeIf { it.isNotBlank() }?.let { "?$it" }.orEmpty()
            if (scheme.isNotEmpty() && host.isNotEmpty()) {
                "$scheme://$host$path$query"
            } else {
                trimmed
            }
        } catch (_: Exception) {
            trimmed
        }
    }

    /**
     * Builds an optimized, reusable Coil [ImageRequest] tailored to the given [tier].
     */
    fun buildRequest(
        context: Context,
        model: String,
        tier: BondlyImageTier,
        cacheVersion: Int = 0,
        allowCrossfade: Boolean = true
    ): ImageRequest {
        val trimmed = model.trim()
        val isLocalUri = trimmed.startsWith("content://") || trimmed.startsWith("file://")
        val diskKey = buildDiskCacheKey(trimmed)
        val memKey = buildMemoryCacheKey(trimmed, tier)

        val builder = ImageRequest.Builder(context)
            .data(trimmed)
            .memoryCachePolicy(if (cacheVersion > 0 && !isLocalUri) CachePolicy.WRITE_ONLY else CachePolicy.ENABLED)
            .diskCachePolicy(
                when {
                    isLocalUri -> CachePolicy.DISABLED
                    cacheVersion > 0 -> CachePolicy.WRITE_ONLY
                    else -> CachePolicy.ENABLED
                }
            )
            .networkCachePolicy(CachePolicy.ENABLED)
            .memoryCacheKey(memKey)
            .diskCacheKey(diskKey)
            .precision(tier.precision)
            .scale(tier.scale)
            .allowRgb565(tier.allowRgb565)
            .crossfade(if (allowCrossfade && tier != BondlyImageTier.AVATAR_SMALL) 160 else 0)

        if (tier.maxWidthPx > 0 && tier.maxHeightPx > 0) {
            builder.size(Size(tier.maxWidthPx, tier.maxHeightPx))
        }

        if (cacheVersion > 0) {
            // Ensure Compose/Coil treats retry as a distinct request even when URL is identical
            builder.setParameter("bondly_retry", cacheVersion, memoryCacheKey = null)
        }

        return builder.build()
    }

    /**
     * Background-preloads ONLY a bounded number of upcoming profile thumbnails into disk & memory cache.
     * Adapts automatically to slow or metered cellular networks to protect mobile data.
     */
    fun preloadThumbnails(
        context: Context,
        urls: List<String>,
        tier: BondlyImageTier = BondlyImageTier.PROFILE_HERO,
        maxCount: Int = 3
    ) {
        if (urls.isEmpty() || !NetworkConnectivityManager.isConnected()) return
        val allowedCount = NetworkConnectivityManager.recommendedPreloadCount(maxCount)
        if (allowedCount <= 0) return

        val appContext = context.applicationContext ?: context
        val imageLoader = Coil.imageLoader(appContext)
        val targets = urls
            .map { it.trim() }
            .filter { it.startsWith("http://") || it.startsWith("https://") }
            .distinct()
            .take(allowedCount)

        for (url in targets) {
            val request = buildRequest(
                context = appContext,
                model = url,
                tier = tier,
                allowCrossfade = false
            )
            imageLoader.enqueue(request)
        }
        Log.d(TAG, "Preloaded ${targets.size} ${tier.name} thumbnail(s) (allowed=$allowedCount)")
    }

    /**
     * Invalidates all cached memory and disk entries for a specific replaced or deleted photo URL.
     */
    @OptIn(ExperimentalCoilApi::class)
    fun invalidateUrl(context: Context, url: String?) {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty()) return
        try {
            val imageLoader = Coil.imageLoader(context.applicationContext ?: context)
            val memoryCache = imageLoader.memoryCache
            if (memoryCache != null) {
                for (tier in BondlyImageTier.entries) {
                    memoryCache.remove(MemoryCache.Key(buildMemoryCacheKey(trimmed, tier)))
                }
            }
            imageLoader.diskCache?.remove(buildDiskCacheKey(trimmed))
            Log.d(TAG, "Invalidated cache entries for updated/removed photo URL")
        } catch (e: Exception) {
            Log.w(TAG, "Cache invalidation warning: ${e.message}")
        }
    }

    /**
     * Computes a compact hex SHA-256 digest so cache keys remain safe for disk filenames.
     */
    internal fun sha256Short(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(24)
        for (i in 0 until 12) {
            sb.append(String.format("%02x", digest[i]))
        }
        return sb.toString()
    }
}
