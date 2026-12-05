package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.UserProfile
import com.example.data.model.UserProfileParser
import com.example.data.repository.BondlyRepository
import com.example.data.repository.ImageUploadRepository
import com.example.data.upload.ProfilePhotoUploadManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class OnboardingUiState(
    val userId: String = "",
    val currentStep: Int = 1,
    val fullName: String = "",
    val birthDay: String = "01",
    val birthMonth: String = "01",
    val birthYear: String = "2000",
    val gender: String = "",
    val selectedState: String = "",
    val city: String = "",
    val bio: String = "",
    val selectedHobbies: Set<String> = emptySet(),
    val datingPreference: String = "Everyone",
    val mobileNumber: String = "",
    val isMobileConfirmed: Boolean = false,
    val hasAcceptedRules: Boolean = false,
    val targetSingleSlotIndex: Int = -1,
    val preservedMemberId: String = "",
    val baseProfile: UserProfile? = null,
    val isSaving: Boolean = false,
    val savingStatusMessage: String? = null,
    val errorMessage: String? = null
)

/**
 * Activity-scoped ViewModel that preserves all Onboarding wizard inputs, active step,
 * target photo picker slot index, and background photo upload queue across:
 * - Photo Picker round-trips
 * - Configuration changes / recompositions
 * - Live Firestore authState transitions (NotCreated -> Incomplete)
 *
 * Uses persistToProfileImmediately = false on ProfilePhotoUploadManager so selecting photos
 * on Step 3 NEVER writes premature partial user documents before Step 4 completes.
 */
class OnboardingViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private var boundUserId: String? = null
    private var _uploadManager: ProfilePhotoUploadManager? = null

    fun getOrCreateUploadManager(
        userId: String,
        repository: BondlyRepository,
        appContext: Context
    ): ProfilePhotoUploadManager {
        val existing = _uploadManager
        if (existing != null && boundUserId == userId) {
            return existing
        }
        existing?.reset()
        val manager = ProfilePhotoUploadManager(
            repository = repository,
            imageRepo = ImageUploadRepository(appContext.applicationContext ?: appContext),
            persistToProfileImmediately = false,
            externalScope = viewModelScope
        )
        _uploadManager = manager
        return manager
    }

    /**
     * Binds onboarding state for a specific authenticated UID.
     * - On first bind for a UID: initializes form fields and initial step from server profile.
     * - On subsequent updates for the SAME UID: NEVER resets currentStep or overwrites user edits
     *   or interrupts background photo uploads; only merges missing server-assigned Member ID or empty remote photo slots.
     */
    fun bindUser(
        userId: String,
        initialProfile: UserProfile?,
        repository: BondlyRepository,
        appContext: Context
    ): ProfilePhotoUploadManager {
        if (userId.isBlank()) {
            return getOrCreateUploadManager(userId, repository, appContext)
        }

        if (boundUserId != userId) {
            boundUserId = userId
            val manager = ProfilePhotoUploadManager(
                repository = repository,
                imageRepo = ImageUploadRepository(appContext.applicationContext ?: appContext),
                persistToProfileImmediately = false,
                externalScope = viewModelScope
            )
            if (!initialProfile?.profilePhotoUrls.isNullOrEmpty()) {
                manager.initializeFromExisting(initialProfile!!.profilePhotoUrls)
            }
            _uploadManager?.reset()
            _uploadManager = manager

            val (initialDay, initialMonth, initialYear) = UserProfileParser.extractDobParts(initialProfile)
            val existingValidMobile = initialProfile?.maskedMobileNumber?.trim()
                ?.matches(Regex("^[6-9][0-9]{9}$")) == true
            val initialMobileConfirmed = initialProfile?.mobileConfirmationStatus == "in_app_confirmed" ||
                initialProfile?.isMobileVerified == true ||
                (existingValidMobile && initialProfile?.profileCompleted == true)

            _uiState.value = OnboardingUiState(
                userId = userId,
                currentStep = UserProfileParser.determineInitialOnboardingStep(initialProfile),
                fullName = initialProfile?.displayName ?: "",
                birthDay = initialDay,
                birthMonth = initialMonth,
                birthYear = initialYear,
                gender = initialProfile?.gender ?: "",
                selectedState = initialProfile?.state?.takeIf { it.isNotBlank() } ?: "",
                city = initialProfile?.city ?: "",
                bio = initialProfile?.bio ?: "",
                selectedHobbies = initialProfile?.interests?.toSet() ?: emptySet(),
                datingPreference = initialProfile?.datingPreference?.takeIf { it.isNotBlank() } ?: "Everyone",
                mobileNumber = initialProfile?.maskedMobileNumber ?: "",
                isMobileConfirmed = initialMobileConfirmed,
                hasAcceptedRules = initialProfile?.rulesAccepted ?: false,
                targetSingleSlotIndex = -1,
                preservedMemberId = initialProfile?.effectiveMemberId.orEmpty(),
                baseProfile = initialProfile
            )
            return manager
        }

        // Same UID update (e.g. snapshot listener delivered update while user is on Step 3 or 4):
        // Preserve step, all form inputs, and all uploads!
        val manager = getOrCreateUploadManager(userId, repository, appContext)
        if (initialProfile != null) {
            if (initialProfile.profilePhotoUrls.isNotEmpty()) {
                manager.initializeFromExisting(initialProfile.profilePhotoUrls)
            }
            _uiState.update { cur ->
                cur.copy(
                    preservedMemberId = cur.preservedMemberId.ifBlank { initialProfile.effectiveMemberId },
                    baseProfile = cur.baseProfile ?: initialProfile
                )
            }
        }
        return manager
    }

    /**
     * Pure state initialization helper for JVM unit testing without Android Context.
     */
    internal fun bindUserForTest(
        userId: String,
        initialProfile: UserProfile?,
        uploadManager: ProfilePhotoUploadManager
    ) {
        if (boundUserId != userId) {
            boundUserId = userId
            _uploadManager = uploadManager
            if (!initialProfile?.profilePhotoUrls.isNullOrEmpty()) {
                uploadManager.initializeFromExisting(initialProfile!!.profilePhotoUrls)
            }
            val (initialDay, initialMonth, initialYear) = UserProfileParser.extractDobParts(initialProfile)
            _uiState.value = OnboardingUiState(
                userId = userId,
                currentStep = UserProfileParser.determineInitialOnboardingStep(initialProfile),
                fullName = initialProfile?.displayName ?: "",
                birthDay = initialDay,
                birthMonth = initialMonth,
                birthYear = initialYear,
                gender = initialProfile?.gender ?: "",
                selectedState = initialProfile?.state?.takeIf { it.isNotBlank() } ?: "",
                city = initialProfile?.city ?: "",
                bio = initialProfile?.bio ?: "",
                selectedHobbies = initialProfile?.interests?.toSet() ?: emptySet(),
                datingPreference = initialProfile?.datingPreference?.takeIf { it.isNotBlank() } ?: "Everyone",
                mobileNumber = initialProfile?.maskedMobileNumber ?: "",
                isMobileConfirmed = initialProfile?.mobileConfirmationStatus == "in_app_confirmed" ||
                    initialProfile?.isMobileVerified == true,
                hasAcceptedRules = initialProfile?.rulesAccepted ?: false,
                preservedMemberId = initialProfile?.effectiveMemberId.orEmpty(),
                baseProfile = initialProfile
            )
        } else if (initialProfile != null) {
            if (initialProfile.profilePhotoUrls.isNotEmpty()) {
                uploadManager.initializeFromExisting(initialProfile.profilePhotoUrls)
            }
            _uiState.update { cur ->
                cur.copy(
                    preservedMemberId = cur.preservedMemberId.ifBlank { initialProfile.effectiveMemberId },
                    baseProfile = cur.baseProfile ?: initialProfile
                )
            }
        }
    }

    fun setCurrentStep(step: Int) {
        _uiState.update { it.copy(currentStep = step.coerceIn(1, 4), errorMessage = null) }
    }

    fun updateFullName(value: String) {
        _uiState.update { it.copy(fullName = value, errorMessage = null) }
    }

    fun updateBirthDay(value: String) {
        if (value.length <= 2) _uiState.update { it.copy(birthDay = value, errorMessage = null) }
    }

    fun updateBirthMonth(value: String) {
        if (value.length <= 2) _uiState.update { it.copy(birthMonth = value, errorMessage = null) }
    }

    fun updateBirthYear(value: String) {
        if (value.length <= 4) _uiState.update { it.copy(birthYear = value, errorMessage = null) }
    }

    fun updateGender(value: String) {
        _uiState.update { it.copy(gender = value, errorMessage = null) }
    }

    fun updateSelectedState(value: String) {
        _uiState.update { it.copy(selectedState = value, errorMessage = null) }
    }

    fun updateCity(value: String) {
        _uiState.update { it.copy(city = value, errorMessage = null) }
    }

    fun updateBio(value: String) {
        _uiState.update { it.copy(bio = value, errorMessage = null) }
    }

    fun toggleHobby(hobby: String) {
        _uiState.update { cur ->
            val next = if (cur.selectedHobbies.contains(hobby)) {
                cur.selectedHobbies - hobby
            } else {
                cur.selectedHobbies + hobby
            }
            cur.copy(selectedHobbies = next, errorMessage = null)
        }
    }

    fun updateMobileNumber(value: String) {
        if (value.length <= 10 && value.all { it.isDigit() }) {
            _uiState.update { cur ->
                cur.copy(
                    mobileNumber = value,
                    isMobileConfirmed = if (value != cur.mobileNumber) false else cur.isMobileConfirmed,
                    errorMessage = null
                )
            }
        }
    }

    fun setMobileConfirmed(confirmed: Boolean) {
        _uiState.update { it.copy(isMobileConfirmed = confirmed, errorMessage = null) }
    }

    fun setHasAcceptedRules(accepted: Boolean) {
        _uiState.update { it.copy(hasAcceptedRules = accepted, errorMessage = null) }
    }

    fun setTargetSingleSlotIndex(index: Int) {
        _uiState.update { it.copy(targetSingleSlotIndex = index) }
    }

    fun consumeTargetSingleSlotIndex(): Int {
        val idx = _uiState.value.targetSingleSlotIndex
        _uiState.update { it.copy(targetSingleSlotIndex = -1) }
        return idx
    }

    fun setErrorMessage(message: String?) {
        _uiState.update { it.copy(errorMessage = message) }
    }

    fun setSaving(saving: Boolean, statusMessage: String? = null) {
        _uiState.update {
            it.copy(
                isSaving = saving,
                savingStatusMessage = if (saving) statusMessage else null,
                errorMessage = if (saving) null else it.errorMessage
            )
        }
    }

    fun onMultiplePhotosSelected(context: Context, uris: List<Uri>) {
        if (uris.isEmpty()) return
        val uid = _uiState.value.userId
        _uploadManager?.onMultiplePhotosSelected(context, uris, uid)
    }

    fun onSinglePhotoSelected(context: Context, uri: Uri?) {
        val slotIndex = consumeTargetSingleSlotIndex()
        if (uri == null || slotIndex !in 0 until ProfilePhotoUploadManager.MAX_SLOTS) return
        val uid = _uiState.value.userId
        _uploadManager?.onSinglePhotoSelected(context, slotIndex, uri, uid)
    }

    fun resetForSignOut() {
        boundUserId = null
        _uploadManager?.reset()
        _uploadManager = null
        _uiState.value = OnboardingUiState()
    }

    override fun onCleared() {
        super.onCleared()
        _uploadManager?.reset()
    }
}
