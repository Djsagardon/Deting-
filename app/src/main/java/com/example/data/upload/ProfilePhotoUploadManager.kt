package com.example.data.upload

import android.content.Context
import android.net.Uri
import android.util.Log
import com.example.data.repository.BondlyRepository
import com.example.data.repository.ImageUploadRepository
import com.example.util.BondlyErrorClassifier
import com.example.util.BondlyImageCache
import com.example.util.NetworkConnectivityManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream

sealed class PhotoSlotState {
    data object Empty : PhotoSlotState()
    data class Selected(val uri: Uri, val cachedRemoteUrl: String? = null) : PhotoSlotState()
    data class Uploading(
        val uri: Uri,
        val progressPercent: Int = 0,
        val cachedRemoteUrl: String? = null,
        val statusLabel: String = "Preparing..."
    ) : PhotoSlotState()
    data class Success(val uri: Uri?, val remoteUrl: String) : PhotoSlotState()
    data class Failed(val uri: Uri, val errorMessage: String, val cachedRemoteUrl: String? = null) : PhotoSlotState()

    val localUri: Uri?
        get() = when (this) {
            is Empty -> null
            is Selected -> uri
            is Uploading -> uri
            is Success -> uri
            is Failed -> uri
        }

    val displayUrl: String?
        get() = when (this) {
            is Success -> remoteUrl
            is Failed -> cachedRemoteUrl ?: uri.toString()
            is Uploading -> uri.toString()
            is Selected -> uri.toString()
            is Empty -> null
        }
}

class ProfilePhotoUploadManager(
    private val repository: BondlyRepository? = null,
    private val imageRepo: ImageUploadRepository = ImageUploadRepository(),
    private val persistToProfileImmediately: Boolean = true,
    externalScope: CoroutineScope? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val connectivityChecker: () -> Boolean = { NetworkConnectivityManager.isConnected() },
    private val customUploader: (suspend (Context, Uri, String, Int) -> Result<String>)? = null,
    private val customRemoteSlotPersister: (suspend (String, Int, String) -> Result<Unit>)? = null,
    private val customRemoteSlotRemover: (suspend (String, Int) -> Result<Unit>)? = null
) {
    companion object {
        private const val TAG = "PhotoUploadManager"
        const val MAX_SLOTS = 5
    }

    private val resolvedRepository: BondlyRepository by lazy { repository ?: BondlyRepository() }
    private val ownsScope: Boolean = externalScope == null
    private val scope: CoroutineScope = externalScope ?: CoroutineScope(ioDispatcher + SupervisorJob())
    private val uploadMutex = Mutex()
    private val stateLock = Any()
    private var activeUploadJob: Job? = null

    // Per-slot version counter prevents stale/cancelled uploads from overwriting newer selections or removals
    private val slotVersions = IntArray(MAX_SLOTS) { 0 }
    // Tracks the original picker URI string per slot to prevent duplicate uploads of the same image
    private val slotSourceKeys = arrayOfNulls<String>(MAX_SLOTS)
    // Tracks previously persisted remote URL per slot so replacements/removals invalidate stale cache entries
    private val previousRemoteUrls = arrayOfNulls<String>(MAX_SLOTS)
    // Tracks app-private staged JPEG files per slot for safe cleanup on completion/clear/reset
    private val stagedFiles = arrayOfNulls<File>(MAX_SLOTS)
    @Volatile
    private var cachedAppContext: Context? = null

    private val _slots = MutableStateFlow<List<PhotoSlotState>>(
        List(MAX_SLOTS) { PhotoSlotState.Empty }
    )
    val slots: StateFlow<List<PhotoSlotState>> = _slots.asStateFlow()

    private val _isSequentialUploading = MutableStateFlow(false)
    val isSequentialUploading: StateFlow<Boolean> = _isSequentialUploading.asStateFlow()

    private val _activeSlotIndex = MutableStateFlow<Int?>(-1)
    val activeSlotIndex: StateFlow<Int?> = _activeSlotIndex.asStateFlow()

    /**
     * Initializes EMPTY slot states with existing remote profile URLs without overwriting
     * any active local selection, ongoing upload, or user edits.
     */
    fun initializeFromExisting(urls: List<String>) {
        synchronized(stateLock) {
            val current = _slots.value.toMutableList()
            var updated = false
            for (i in 0 until MAX_SLOTS) {
                val existingUrl = urls.getOrNull(i)
                if (!existingUrl.isNullOrBlank() && current[i] is PhotoSlotState.Empty) {
                    current[i] = PhotoSlotState.Success(null, existingUrl)
                    slotSourceKeys[i] = existingUrl
                    previousRemoteUrls[i] = existingUrl
                    updated = true
                }
            }
            if (updated) {
                _slots.value = current
            }
        }
    }

    /**
     * Assigns multiple selected images from a single gallery operation into the 5 slots.
     * Fills empty or failed slots sequentially without overwriting already uploaded photos
     * or duplicating identical in-flight/uploaded URIs.
     */
    fun onMultiplePhotosSelected(context: Context, uris: List<Uri>, userId: String = "") {
        if (uris.isEmpty()) return

        val appContext = context.applicationContext ?: context
        val distinctUris = uris.distinctBy { it.toString() }
        var changed = false

        synchronized(stateLock) {
            val current = _slots.value.toMutableList()
            var uriIndex = 0

            if (distinctUris.size == MAX_SLOTS) {
                for (i in 0 until MAX_SLOTS) {
                    val targetUri = distinctUris[i]
                    val targetKey = targetUri.toString()
                    val existing = current[i]
                    if (slotSourceKeys[i] == targetKey &&
                        (existing is PhotoSlotState.Success || existing is PhotoSlotState.Uploading || existing is PhotoSlotState.Selected)
                    ) {
                        continue
                    }
                    slotVersions[i]++
                    slotSourceKeys[i] = targetKey
                    current[i] = PhotoSlotState.Selected(targetUri)
                    changed = true
                }
            } else {
                // Fill empty or failed slots first
                for (i in 0 until MAX_SLOTS) {
                    if (uriIndex >= distinctUris.size) break
                    val slot = current[i]
                    if (slot is PhotoSlotState.Empty || slot is PhotoSlotState.Failed) {
                        val targetUri = distinctUris[uriIndex]
                        slotVersions[i]++
                        slotSourceKeys[i] = targetUri.toString()
                        current[i] = PhotoSlotState.Selected(targetUri)
                        uriIndex++
                        changed = true
                    }
                }

                // If there are still selected URIs, replace queued Selected slots (never overwriting Success/Uploading)
                for (i in 0 until MAX_SLOTS) {
                    if (uriIndex >= distinctUris.size) break
                    val slot = current[i]
                    if (slot is PhotoSlotState.Selected) {
                        val targetUri = distinctUris[uriIndex]
                        if (slotSourceKeys[i] != targetUri.toString()) {
                            slotVersions[i]++
                            slotSourceKeys[i] = targetUri.toString()
                            current[i] = PhotoSlotState.Selected(targetUri)
                            changed = true
                        }
                        uriIndex++
                    }
                }
            }

            if (changed) {
                _slots.value = current
            }
        }

        if (changed) {
            triggerSequentialUpload(appContext, userId)
        }
    }

    /**
     * Sets a single photo into a specific slot and starts/resumes background upload
     * without duplicating an identical already-uploading or already-uploaded URI.
     */
    fun onSinglePhotoSelected(context: Context, slotIndex: Int, uri: Uri, userId: String = "") {
        if (slotIndex !in 0 until MAX_SLOTS) return

        val appContext = context.applicationContext ?: context
        val uriKey = uri.toString()
        var shouldTrigger = false

        synchronized(stateLock) {
            val current = _slots.value.toMutableList()
            val existing = current[slotIndex]
            if (slotSourceKeys[slotIndex] == uriKey &&
                (existing is PhotoSlotState.Success || existing is PhotoSlotState.Uploading || existing is PhotoSlotState.Selected)
            ) {
                return
            }
            slotVersions[slotIndex]++
            slotSourceKeys[slotIndex] = uriKey
            current[slotIndex] = PhotoSlotState.Selected(uri)
            _slots.value = current
            shouldTrigger = true
        }

        if (shouldTrigger) {
            triggerSequentialUpload(appContext, userId)
        }
    }

    /**
     * Retries uploading a specific failed slot without restarting other successful slots.
     * If remote image upload previously succeeded, reuses cachedRemoteUrl for Firestore persistence.
     */
    fun retrySlot(context: Context, slotIndex: Int, userId: String = "") {
        if (slotIndex !in 0 until MAX_SLOTS) return
        val appContext = context.applicationContext ?: context
        var shouldTrigger = false

        synchronized(stateLock) {
            val current = _slots.value.toMutableList()
            val slot = current[slotIndex]
            if (slot is PhotoSlotState.Failed) {
                slotVersions[slotIndex]++
                current[slotIndex] = PhotoSlotState.Selected(slot.uri, cachedRemoteUrl = slot.cachedRemoteUrl)
                _slots.value = current
                shouldTrigger = true
            }
        }

        if (shouldTrigger) {
            triggerSequentialUpload(appContext, userId)
        }
    }

    /**
     * Retries all currently failed slots.
     */
    fun retryAllFailed(context: Context, userId: String = "") {
        val appContext = context.applicationContext ?: context
        var hasFailed = false

        synchronized(stateLock) {
            val current = _slots.value.toMutableList()
            for (i in 0 until MAX_SLOTS) {
                val slot = current[i]
                if (slot is PhotoSlotState.Failed) {
                    slotVersions[i]++
                    current[i] = PhotoSlotState.Selected(slot.uri, cachedRemoteUrl = slot.cachedRemoteUrl)
                    hasFailed = true
                }
            }
            if (hasFailed) {
                _slots.value = current
            }
        }

        if (hasFailed) {
            triggerSequentialUpload(appContext, userId)
        }
    }

    /**
     * Clears a specific slot back to Empty. Increments slot version so any in-flight upload
     * for this slot cannot overwrite the removal. Only removes from Firestore immediately
     * when persistToProfileImmediately is true.
     */
    fun clearSlot(slotIndex: Int, userId: String = "", context: Context? = null) {
        if (slotIndex !in 0 until MAX_SLOTS) return
        val removedRemoteUrl: String?
        synchronized(stateLock) {
            val prevSlot = _slots.value.getOrNull(slotIndex)
            removedRemoteUrl = (prevSlot as? PhotoSlotState.Success)?.remoteUrl ?: previousRemoteUrls[slotIndex]
            slotVersions[slotIndex]++
            slotSourceKeys[slotIndex] = null
            previousRemoteUrls[slotIndex] = null
            val prevStaged = stagedFiles[slotIndex]
            stagedFiles[slotIndex] = null
            prevStaged?.let { runCatching { it.delete() } }
            val current = _slots.value.toMutableList()
            current[slotIndex] = PhotoSlotState.Empty
            _slots.value = current
        }

        val ctx = context?.applicationContext ?: cachedAppContext
        if (ctx != null && !removedRemoteUrl.isNullOrBlank()) {
            BondlyImageCache.invalidateUrl(ctx, removedRemoteUrl)
        }

        if (persistToProfileImmediately && userId.isNotEmpty()) {
            scope.launch(ioDispatcher) {
                try {
                    val remover = customRemoteSlotRemover
                    if (remover != null) {
                        remover(userId, slotIndex)
                    } else {
                        resolvedRepository.removePhotoSlot(userId, slotIndex)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "Remote slot removal note for slot $slotIndex: ${e.message}")
                }
            }
        }
    }

    /**
     * Moves an existing uploaded photo slot to index 0 (Primary Profile Photo) without
     * deleting or re-uploading any photo, keeping all 5 slots intact.
     */
    fun promoteSlotToPrimary(
        slotIndex: Int,
        userId: String = "",
        onComplete: (Result<Unit>) -> Unit = {}
    ) {
        if (slotIndex <= 0 || slotIndex >= MAX_SLOTS) return
        val previousSlots: List<PhotoSlotState>
        val previousKeys: Array<String?>
        synchronized(stateLock) {
            val current = _slots.value.toMutableList()
            if (current[slotIndex] !is PhotoSlotState.Success) return
            previousSlots = current.toList()
            previousKeys = slotSourceKeys.copyOf()

            val chosenSlot = current.removeAt(slotIndex)
            current.add(0, chosenSlot)

            val chosenKey = slotSourceKeys[slotIndex]
            for (i in slotIndex downTo 1) {
                slotSourceKeys[i] = slotSourceKeys[i - 1]
                slotVersions[i]++
            }
            slotSourceKeys[0] = chosenKey
            slotVersions[0]++
            _slots.value = current
        }

        if (persistToProfileImmediately && userId.isNotEmpty()) {
            scope.launch(ioDispatcher) {
                val res = resolvedRepository.setPrimaryPhoto(userId, slotIndex)
                if (res.isFailure) {
                    synchronized(stateLock) {
                        _slots.value = previousSlots
                        for (i in 0 until MAX_SLOTS) {
                            slotSourceKeys[i] = previousKeys[i]
                            slotVersions[i]++
                        }
                    }
                    withContext(Dispatchers.Main) {
                        onComplete(Result.failure(res.exceptionOrNull() ?: Exception("Could not update primary photo.")))
                    }
                } else {
                    withContext(Dispatchers.Main) {
                        onComplete(Result.success(Unit))
                    }
                }
            }
        } else {
            onComplete(Result.success(Unit))
        }
    }

    /**
     * Suspends until all currently queued/uploading photos have reached a terminal state
     * (Success, Failed, or Empty). Returns true iff all 5 slots succeeded.
     */
    suspend fun awaitPendingUploads(): Boolean {
        combine(_isSequentialUploading, _slots) { running, currentSlots ->
            val hasPending = currentSlots.any { it is PhotoSlotState.Selected || it is PhotoSlotState.Uploading }
            !running && !hasPending
        }.first { done -> done }
        return allUploaded()
    }

    /**
     * Resets all slots and cancels any background upload work (e.g. on sign-out or account switch).
     */
    fun reset() {
        val jobToCancel: Job?
        val filesToDelete: List<File>
        synchronized(stateLock) {
            jobToCancel = activeUploadJob
            activeUploadJob = null
            filesToDelete = stagedFiles.filterNotNull()
            for (i in 0 until MAX_SLOTS) {
                slotVersions[i]++
                slotSourceKeys[i] = null
                stagedFiles[i] = null
            }
            _slots.value = List(MAX_SLOTS) { PhotoSlotState.Empty }
            _activeSlotIndex.value = -1
            _isSequentialUploading.value = false
        }
        jobToCancel?.cancel()
        filesToDelete.forEach { runCatching { it.delete() } }
    }

    fun close() {
        reset()
        if (ownsScope) {
            scope.cancel()
        }
    }

    /**
     * Compresses and stages a temporary Photo Picker content:// URI once into an app-private JPEG
     * on IO so retries reuse the compact resized JPEG without re-decoding or losing URI permissions.
     */
    private suspend fun stageUriIfNeeded(appContext: Context, uri: Uri, userId: String, slotIndex: Int, version: Int): Uri {
        if (uri.scheme == "http" || uri.scheme == "https") {
            return uri
        }
        return withContext(ioDispatcher) {
            val safeUser = userId.ifBlank { "onboarding" }.replace(Regex("[^a-zA-Z0-9_-]"), "_")
            val dir = File(appContext.cacheDir, "bondly_staged_photos/$safeUser")
            val stagedFile = File(dir, "slot_${slotIndex}_v${version}.jpg")

            // If this URI is already our staged compressed JPEG for this slot, reuse it directly
            if (uri.scheme == "file" && uri.path == stagedFile.absolutePath && stagedFile.exists() && stagedFile.length() > 0L) {
                return@withContext uri
            }

            try {
                if (!dir.exists()) dir.mkdirs()
                val compressed = ImageUploadRepository.compressImageUri(appContext, uri, stagedFile)
                if (compressed?.file != null && compressed.file.exists() && compressed.file.length() > 0L) {
                    val prev = synchronized(stateLock) {
                        val old = stagedFiles[slotIndex]
                        if (slotVersions[slotIndex] == version) {
                            stagedFiles[slotIndex] = compressed.file
                        }
                        old
                    }
                    if (prev != null && prev.absolutePath != compressed.file.absolutePath) {
                        runCatching { prev.delete() }
                    }
                    return@withContext Uri.fromFile(compressed.file)
                }

                // Fallback: copy raw stream only if direct compression could not run (e.g. non-bitmap stream)
                if (uri.scheme == "file") {
                    return@withContext uri
                }
                appContext.contentResolver.openInputStream(uri)?.use { input ->
                    FileOutputStream(stagedFile).use { output ->
                        input.copyTo(output)
                    }
                } ?: return@withContext uri
                if (stagedFile.exists() && stagedFile.length() > 0L) {
                    synchronized(stateLock) {
                        if (slotVersions[slotIndex] == version) {
                            stagedFiles[slotIndex] = stagedFile
                        }
                    }
                    Uri.fromFile(stagedFile)
                } else {
                    uri
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Staging photo URI fallback to direct URI: ${e.javaClass.simpleName}")
                uri
            }
        }
    }

    private fun deleteStagedFileIfMatches(slotIndex: Int, expectedVersion: Int) {
        val toDelete = synchronized(stateLock) {
            if (slotVersions[slotIndex] == expectedVersion) {
                val f = stagedFiles[slotIndex]
                stagedFiles[slotIndex] = null
                f
            } else {
                null
            }
        }
        toDelete?.let { runCatching { it.delete() } }
    }

    /**
     * Starts or continues the background queue to upload images sequentially on Dispatchers.IO.
     * Never blocks UI navigation.
     */
    private fun triggerSequentialUpload(appContext: Context, userId: String) {
        cachedAppContext = appContext.applicationContext ?: appContext
        synchronized(stateLock) {
            if (activeUploadJob?.isActive == true) {
                return
            }
            _isSequentialUploading.value = true
            activeUploadJob = scope.launch(ioDispatcher) {
                uploadMutex.withLock {
                    try {
                        while (isActive) {
                            var nextIndex = -1
                            var selectedSlot: PhotoSlotState.Selected? = null
                            var capturedVersion = 0

                            synchronized(stateLock) {
                                val currentSlots = _slots.value
                                nextIndex = currentSlots.indexOfFirst { it is PhotoSlotState.Selected }
                                if (nextIndex != -1) {
                                    selectedSlot = currentSlots[nextIndex] as PhotoSlotState.Selected
                                    capturedVersion = slotVersions[nextIndex]
                                    val updated = currentSlots.toMutableList()
                                    updated[nextIndex] = PhotoSlotState.Uploading(
                                        uri = selectedSlot!!.uri,
                                        progressPercent = 10,
                                        cachedRemoteUrl = selectedSlot!!.cachedRemoteUrl,
                                        statusLabel = "Optimizing..."
                                    )
                                    _slots.value = updated
                                    _activeSlotIndex.value = nextIndex
                                } else {
                                    // Atomically clear active job & running flag while holding stateLock
                                    // so a concurrently queued Selected slot can never be stranded.
                                    _activeSlotIndex.value = -1
                                    _isSequentialUploading.value = false
                                    activeUploadJob = null
                                }
                            }

                            if (nextIndex == -1 || selectedSlot == null) {
                                break
                            }

                            val originalUri = selectedSlot!!.uri
                            val cachedRemoteUrl = selectedSlot!!.cachedRemoteUrl

                            // Compress & stage once into app-private cache so retries never re-decode or lose URI permissions
                            val durableUri = if (customUploader == null && cachedRemoteUrl.isNullOrEmpty()) {
                                stageUriIfNeeded(appContext, originalUri, userId, nextIndex, capturedVersion)
                            } else {
                                originalUri
                            }

                            if (!isVersionCurrent(nextIndex, capturedVersion)) {
                                continue
                            }

                            updateSlotStateIfVersionMatches(
                                nextIndex,
                                capturedVersion,
                                PhotoSlotState.Uploading(
                                    uri = durableUri,
                                    progressPercent = 20,
                                    cachedRemoteUrl = cachedRemoteUrl,
                                    statusLabel = if (!cachedRemoteUrl.isNullOrEmpty()) "Saving..." else "Uploading..."
                                )
                            )

                            Log.d(TAG, "Starting background upload for slot $nextIndex (persistNow=$persistToProfileImmediately)")

                            if (!connectivityChecker()) {
                                updateSlotStateIfVersionMatches(
                                    nextIndex,
                                    capturedVersion,
                                    PhotoSlotState.Failed(
                                        durableUri,
                                        "No internet connection. Please connect to the internet and tap Retry.",
                                        cachedRemoteUrl = cachedRemoteUrl
                                    )
                                )
                                continue
                            }

                            // Reuse cached remote URL if ImgBB already succeeded and only Firestore save failed earlier
                            val remoteUrlResult = if (!cachedRemoteUrl.isNullOrEmpty()) {
                                Result.success(cachedRemoteUrl)
                            } else {
                                try {
                                    val uploader = customUploader
                                    if (uploader != null) {
                                        uploader(appContext, durableUri, userId, nextIndex)
                                    } else {
                                        imageRepo.uploadProfilePhoto(
                                            appContext = appContext,
                                            uri = durableUri,
                                            userId = userId,
                                            slotIndex = nextIndex,
                                            onProgress = { pct ->
                                                updateSlotStateIfVersionMatches(
                                                    nextIndex,
                                                    capturedVersion,
                                                    PhotoSlotState.Uploading(
                                                        uri = durableUri,
                                                        progressPercent = pct.coerceIn(20, 84),
                                                        cachedRemoteUrl = null,
                                                        statusLabel = "Uploading ${pct.coerceIn(0, 99)}%"
                                                    )
                                                )
                                            },
                                            onRetrying = { attempt, maxAttempts ->
                                                updateSlotStateIfVersionMatches(
                                                    nextIndex,
                                                    capturedVersion,
                                                    PhotoSlotState.Uploading(
                                                        uri = durableUri,
                                                        progressPercent = 25,
                                                        cachedRemoteUrl = null,
                                                        statusLabel = "Retrying ($attempt/$maxAttempts)..."
                                                    )
                                                )
                                            }
                                        )
                                    }
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    Result.failure(e)
                                }
                            }

                            if (!isVersionCurrent(nextIndex, capturedVersion)) {
                                Log.d(TAG, "Discarding stale upload result for slot $nextIndex (replaced or removed)")
                                continue
                            }

                            remoteUrlResult.onSuccess { remoteUrl ->
                                if (!ImageUploadRepository.isValidHttpImageUrl(remoteUrl)) {
                                    updateSlotStateIfVersionMatches(
                                        nextIndex,
                                        capturedVersion,
                                        PhotoSlotState.Failed(
                                            durableUri,
                                            "Photo upload returned an invalid image URL. Please tap Retry.",
                                            cachedRemoteUrl = null
                                        )
                                    )
                                    return@onSuccess
                                }

                                if (persistToProfileImmediately && userId.isNotEmpty()) {
                                    updateSlotStateIfVersionMatches(
                                        nextIndex,
                                        capturedVersion,
                                        PhotoSlotState.Uploading(
                                            uri = durableUri,
                                            progressPercent = 90,
                                            cachedRemoteUrl = remoteUrl,
                                            statusLabel = "Saving..."
                                        )
                                    )
                                    val saveResult = try {
                                        val persister = customRemoteSlotPersister
                                        if (persister != null) {
                                            persister(userId, nextIndex, remoteUrl)
                                        } else {
                                            resolvedRepository.updatePhotoSlotUrl(userId, nextIndex, remoteUrl)
                                        }
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (e: Exception) {
                                        Result.failure(e)
                                    }

                                    if (saveResult.isSuccess) {
                                        val oldUrl = synchronized(stateLock) {
                                            val prev = previousRemoteUrls[nextIndex]
                                            previousRemoteUrls[nextIndex] = remoteUrl
                                            prev
                                        }
                                        if (!oldUrl.isNullOrBlank() && oldUrl != remoteUrl) {
                                            BondlyImageCache.invalidateUrl(appContext, oldUrl)
                                        }
                                        deleteStagedFileIfMatches(nextIndex, capturedVersion)
                                        updateSlotStateIfVersionMatches(
                                            nextIndex,
                                            capturedVersion,
                                            PhotoSlotState.Success(durableUri, remoteUrl)
                                        )
                                    } else {
                                        val saveErr = saveResult.exceptionOrNull()
                                        val errFriendly = BondlyErrorClassifier.getUserFriendlyMessage(saveErr)
                                        updateSlotStateIfVersionMatches(
                                            nextIndex,
                                            capturedVersion,
                                            PhotoSlotState.Failed(
                                                durableUri,
                                                "Photo uploaded, but server failed to save: $errFriendly",
                                                cachedRemoteUrl = remoteUrl
                                            )
                                        )
                                    }
                                } else {
                                    val oldUrl = synchronized(stateLock) {
                                        val prev = previousRemoteUrls[nextIndex]
                                        previousRemoteUrls[nextIndex] = remoteUrl
                                        prev
                                    }
                                    if (!oldUrl.isNullOrBlank() && oldUrl != remoteUrl) {
                                        BondlyImageCache.invalidateUrl(appContext, oldUrl)
                                    }
                                    deleteStagedFileIfMatches(nextIndex, capturedVersion)
                                    updateSlotStateIfVersionMatches(
                                        nextIndex,
                                        capturedVersion,
                                        PhotoSlotState.Success(durableUri, remoteUrl)
                                    )
                                }
                            }.onFailure { err ->
                                val friendlyMsg = BondlyErrorClassifier.getUserFriendlyMessage(err)
                                Log.e(TAG, "Slot $nextIndex upload failed: $friendlyMsg")
                                updateSlotStateIfVersionMatches(
                                    nextIndex,
                                    capturedVersion,
                                    PhotoSlotState.Failed(
                                        durableUri,
                                        friendlyMsg,
                                        cachedRemoteUrl = null
                                    )
                                )
                            }
                        }
                    } finally {
                        synchronized(stateLock) {
                            _activeSlotIndex.value = -1
                            _isSequentialUploading.value = false
                            activeUploadJob = null
                        }
                    }
                }
            }
        }
    }

    private fun isVersionCurrent(index: Int, expectedVersion: Int): Boolean {
        synchronized(stateLock) {
            return index in 0 until MAX_SLOTS && slotVersions[index] == expectedVersion
        }
    }

    private fun updateSlotStateIfVersionMatches(index: Int, expectedVersion: Int, state: PhotoSlotState) {
        synchronized(stateLock) {
            if (index in 0 until MAX_SLOTS && slotVersions[index] == expectedVersion) {
                val current = _slots.value.toMutableList()
                current[index] = state
                _slots.value = current
            }
        }
    }

    fun allUploaded(): Boolean {
        val current = _slots.value
        return current.size == MAX_SLOTS && current.all { it is PhotoSlotState.Success }
    }

    fun getSuccessfulUrls(): List<String> {
        return _slots.value.mapNotNull {
            (it as? PhotoSlotState.Success)?.remoteUrl
        }
    }

    fun countSuccessful(): Int {
        return _slots.value.count { it is PhotoSlotState.Success }
    }

    /**
     * Counts slots that have an active photo chosen (Selected, Uploading, or Success).
     */
    fun countReadyOrInFlight(): Int {
        return _slots.value.count {
            it is PhotoSlotState.Selected || it is PhotoSlotState.Uploading || it is PhotoSlotState.Success
        }
    }

    /**
     * Counts all non-empty slots (including Failed slots that still hold a local URI for retry),
     * enabling immediate Step 3 -> Step 4 navigation while background uploads or retries proceed.
     */
    fun countSelectedOrActive(): Int {
        return _slots.value.count { it !is PhotoSlotState.Empty }
    }

    fun countInProgress(): Int {
        return _slots.value.count { it is PhotoSlotState.Selected || it is PhotoSlotState.Uploading }
    }

    fun countFailed(): Int {
        return _slots.value.count { it is PhotoSlotState.Failed }
    }

    fun hasPendingUploads(): Boolean {
        return _isSequentialUploading.value || countInProgress() > 0
    }
}
