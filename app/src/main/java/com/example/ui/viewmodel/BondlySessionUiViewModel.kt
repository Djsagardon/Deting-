package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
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
 * Activity-scoped ViewModel backed by SavedStateHandle that preserves in-app navigation stack
 * and Photo Management upload state across Photo Picker round-trips, Activity configuration changes,
 * and OS process recreation. Prevents unexpected back-to-home navigation when selecting profile photos.
 */
class BondlySessionUiViewModel(
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : ViewModel() {

    companion object {
        private const val KEY_BOUND_UID = "session_bound_uid"
        private const val KEY_SELECTED_TAB = "session_selected_tab"
        private const val KEY_SCREEN_TAG = "session_screen_tag"
        private const val KEY_TARGET_SLOT = "session_photo_target_slot"

        private const val TAG_MAIN = "main"
        private const val TAG_PHOTO_MANAGEMENT = "photo_management"
        private const val TAG_EDIT_PROFILE = "edit_profile"
        private const val TAG_SETTINGS = "settings"
        private const val TAG_BCOIN_CENTER = "bcoin_center"
    }

    private var boundUserId: String? = null

    private val _currentScreen = MutableStateFlow<Screen>(Screen.Main)
    val currentScreen: StateFlow<Screen> = _currentScreen.asStateFlow()

    private val _selectedTab = MutableStateFlow(0)
    val selectedTab: StateFlow<Int> = _selectedTab.asStateFlow()

    private val _pendingChatPartnerUid = MutableStateFlow<String?>(null)
    val pendingChatPartnerUid: StateFlow<String?> = _pendingChatPartnerUid.asStateFlow()

    private val screenStack = ArrayDeque<Screen>()

    // PhotoManagementScreen state preserved across picker launches & process recreation
    private var photoManagerUserId: String? = null
    private var photoUploadManager: ProfilePhotoUploadManager? = null

    var targetSinglePhotoSlotIndex: Int
        get() = savedStateHandle.get<Int>(KEY_TARGET_SLOT) ?: -1
        set(value) {
            savedStateHandle[KEY_TARGET_SLOT] = value
        }

    private fun persistScreenState(screen: Screen) {
        val tag = when (screen) {
            is Screen.PhotoManagement -> TAG_PHOTO_MANAGEMENT
            is Screen.EditProfile -> TAG_EDIT_PROFILE
            is Screen.Settings -> TAG_SETTINGS
            is Screen.BcoinCenter -> TAG_BCOIN_CENTER
            else -> TAG_MAIN
        }
        savedStateHandle[KEY_SCREEN_TAG] = tag
    }

    fun bindSession(userId: String) {
        if (boundUserId != userId) {
            val savedUid = savedStateHandle.get<String>(KEY_BOUND_UID)
            boundUserId = userId
            if (savedUid == userId) {
                _selectedTab.value = savedStateHandle.get<Int>(KEY_SELECTED_TAB) ?: 0
                val restoredScreen = when (savedStateHandle.get<String>(KEY_SCREEN_TAG)) {
                    TAG_PHOTO_MANAGEMENT -> Screen.PhotoManagement
                    TAG_EDIT_PROFILE -> Screen.EditProfile
                    TAG_SETTINGS -> Screen.Settings
                    TAG_BCOIN_CENTER -> Screen.BcoinCenter
                    else -> Screen.Main
                }
                screenStack.clear()
                if (restoredScreen !is Screen.Main) {
                    screenStack.addLast(Screen.Main)
                }
                _currentScreen.value = restoredScreen
                return
            }

            savedStateHandle[KEY_BOUND_UID] = userId
            savedStateHandle[KEY_SELECTED_TAB] = 0
            savedStateHandle[KEY_SCREEN_TAG] = TAG_MAIN
            savedStateHandle[KEY_TARGET_SLOT] = -1

            screenStack.clear()
            _currentScreen.value = Screen.Main
            _selectedTab.value = 0
            _pendingChatPartnerUid.value = null
            photoUploadManager?.reset()
            photoUploadManager = null
            photoManagerUserId = null
        }
    }

    fun navigateTo(screen: Screen) {
        screenStack.addLast(_currentScreen.value)
        _currentScreen.value = screen
        persistScreenState(screen)
    }

    fun navigateBack() {
        val next = if (screenStack.isNotEmpty()) {
            screenStack.removeLast()
        } else {
            Screen.Main
        }
        _currentScreen.value = next
        persistScreenState(next)
    }

    fun resetToMainTab(tab: Int) {
        screenStack.clear()
        _selectedTab.value = tab
        savedStateHandle[KEY_SELECTED_TAB] = tab
        _currentScreen.value = Screen.Main
        persistScreenState(Screen.Main)
    }

    fun setSelectedTab(tab: Int) {
        _selectedTab.value = tab
        savedStateHandle[KEY_SELECTED_TAB] = tab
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
        listOf(KEY_BOUND_UID, KEY_SELECTED_TAB, KEY_SCREEN_TAG, KEY_TARGET_SLOT).forEach {
            savedStateHandle.remove<Any>(it)
        }
        screenStack.clear()
        _currentScreen.value = Screen.Main
        _selectedTab.value = 0
        _pendingChatPartnerUid.value = null
        photoUploadManager?.reset()
        photoUploadManager = null
        photoManagerUserId = null
    }

    override fun onCleared() {
        super.onCleared()
        photoUploadManager?.reset()
    }
}
