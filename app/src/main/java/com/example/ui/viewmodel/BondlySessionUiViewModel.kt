package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.repository.BondlyRepository
import com.example.data.repository.ImageUploadRepository
import com.example.data.upload.ProfilePhotoUploadManager
import com.example.ui.Screen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Activity-scoped ViewModel that preserves in-app navigation stack and Photo Management
 * upload state across Photo Picker round-trips and Activity configuration changes.
 * Prevents unexpected back-to-home navigation when selecting profile photos.
 */
class BondlySessionUiViewModel : ViewModel() {

    private var boundUserId: String? = null

    private val _currentScreen = MutableStateFlow<Screen>(Screen.Main)
    val currentScreen: StateFlow<Screen> = _currentScreen.asStateFlow()

    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val _pendingChatPartnerUid = MutableStateFlow<String?>(null)
    val pendingChatPartnerUid: StateFlow<String?> = _pendingChatPartnerUid.asStateFlow()

    private val screenStack = ArrayDeque<Screen>()

    // PhotoManagementScreen state preserved across picker launches
    private var photoManagerUserId: String? = null
    private var photoUploadManager: ProfilePhotoUploadManager? = null
    var targetSinglePhotoSlotIndex: Int = -1

    fun bindSession(userId: String) {
        if (boundUserId != userId) {
            boundUserId = userId
            screenStack.clear()
            _currentScreen.value = Screen.Main
            _selectedTab.value = 0
            _pendingChatPartnerUid.value = null
            photoUploadManager?.reset()
            photoUploadManager = null
            photoManagerUserId = null
            targetSinglePhotoSlotIndex = -1
        }
    }

    fun navigateTo(screen: Screen) {
        screenStack.addLast(_currentScreen.value)
        _currentScreen.value = screen
    }

    fun navigateBack() {
        _currentScreen.value = if (screenStack.isNotEmpty()) {
            screenStack.removeLast()
        } else {
            Screen.Main
        }
    }

    fun resetToMainTab(tab: Int) {
        screenStack.clear()
        _selectedTab.value = tab
        _currentScreen.value = Screen.Main
    }

    fun setSelectedTab(tab: Int) {
        _selectedTab.value = tab
    }

    fun setPendingChatPartner(uid: String?) {
        _pendingChatPartnerUid.value = uid
    }

    fun getOrCreatePhotoManager(
        userId: String,
        existingPhotoUrls: List<String>,
        repository: BondlyRepository,
        appContext: Context
    ): ProfilePhotoUploadManager {
        val existing = photoUploadManager
        if (existing != null && photoManagerUserId == userId) {
            if (existingPhotoUrls.isNotEmpty()) {
                existing.initializeFromExisting(existingPhotoUrls)
            }
            return existing
        }
        existing?.reset()
        val manager = ProfilePhotoUploadManager(
            repository = repository,
            imageRepo = ImageUploadRepository(appContext.applicationContext ?: appContext),
            persistToProfileImmediately = true,
            externalScope = viewModelScope
        ).apply {
            if (existingPhotoUrls.isNotEmpty()) {
                initializeFromExisting(existingPhotoUrls)
            }
        }
        photoManagerUserId = userId
        photoUploadManager = manager
        return manager
    }

    fun onPhotoManagementMultipleSelected(context: Context, uris: List<Uri>, userId: String) {
        if (uris.isEmpty()) return
        photoUploadManager?.onMultiplePhotosSelected(context, uris, userId)
    }

    fun onPhotoManagementSingleSelected(context: Context, uri: Uri?, userId: String) {
        val slot = targetSinglePhotoSlotIndex
        targetSinglePhotoSlotIndex = -1
        if (uri == null || slot !in 0 until ProfilePhotoUploadManager.MAX_SLOTS) return
        photoUploadManager?.onSinglePhotoSelected(context, slot, uri, userId)
    }

    fun resetForSignOut() {
        boundUserId = null
        screenStack.clear()
        _currentScreen.value = Screen.Main
        _selectedTab.value = 0
        _pendingChatPartnerUid.value = null
        photoUploadManager?.reset()
        photoUploadManager = null
        photoManagerUserId = null
        targetSinglePhotoSlotIndex = -1
    }

    override fun onCleared() {
        super.onCleared()
        photoUploadManager?.reset()
    }
}
