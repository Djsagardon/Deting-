package com.example.ui.viewmodel

import android.content.Context
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.model.UserProfile
import com.example.data.model.UserProfileParser
import com.example.data.repository.BondlyRepository
import com.example.data.repository.ImageUploadRepository
import com.example.data.upload.PhotoSlotState
import com.example.data.upload.ProfilePhotoUploadManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class OnboardingUiState(
    val userId: String = "",
    val currentStep: Int = 1,
    val fullName: String = "",
    val birthDay: String = "",
    val birthMonth: String = "",
    val birthYear: String = "",
    val gender: String = "",
    val selectedState: String = "",
    val city: String = "",
    val bio: String = "",
    val selectedHobbies: Set<String> = emptySet(),
    val datingPreference: String = "Everyone",
    val mobileNumber: String = "",
    val isMobileConfirmed: Boolean = false,
    val hasAcceptedRules: Boolean = false,
    val faceVerificationStatus: String = "not_started",
    val faceVerificationMethod: String = "",
    val faceVerificationReason: String = "",
    val faceVerificationAttempts: Int = 0,
    val faceVerificationConsentGiven: Boolean = false,
    val targetSingleSlotIndex: Int = -1,
    val preservedMemberId: String = "",
    val baseProfile: UserProfile? = null,
    val isSaving: Boolean = false,
    val savingStatusMessage: String? = null,
    val errorMessage: String? = null
)

/**
 * Activity-scoped ViewModel backed by SavedStateHandle that preserves all Onboarding wizard inputs,
 * active step, target photo picker slot index, and background photo upload queue across:
 * - Photo Picker round-trips (including OS process recreation under memory pressure)
 * - Configuration changes / recompositions
 * - Live Firestore authState transitions (NotCreated -> Incomplete)
 *
 * Uses persistToProfileImmediately = false on ProfilePhotoUploadManager so selecting photos
 * on Step 3 NEVER writes premature partial user documents before Step 4 completes.
 */
class OnboardingViewModel(
    private val savedStateHandle: SavedStateHandle = SavedStateHandle()
) : ViewModel() {

    companion object {
        private const val KEY_USER_ID = "onboarding_user_id"
        private const val KEY_STEP = "onboarding_current_step"
        private const val KEY_FULL_NAME = "onboarding_full_name"
        private const val KEY_BIRTH_DAY = "onboarding_birth_day"
        private const val KEY_BIRTH_MONTH = "onboarding_birth_month"
        private const val KEY_BIRTH_YEAR = "onboarding_birth_year"
        private const val KEY_GENDER = "onboarding_gender"
        private const val KEY_STATE = "onboarding_state"
        private const val KEY_CITY = "onboarding_city"
        private const val KEY_BIO = "onboarding_bio"
        private const val KEY_HOBBIES = "onboarding_hobbies"
        private const val KEY_DATING_PREF = "onboarding_dating_pref"
        private const val KEY_MOBILE = "onboarding_mobile"
        private const val KEY_MOBILE_CONFIRMED = "onboarding_mobile_confirmed"
        private const val KEY_RULES_ACCEPTED = "onboarding_rules_accepted"
        private const val KEY_FACE_STATUS = "onboarding_face_status"
        private const val KEY_FACE_METHOD = "onboarding_face_method"
        private const val KEY_FACE_REASON = "onboarding_face_reason"
        private const val KEY_FACE_ATTEMPTS = "onboarding_face_attempts"
        private const val KEY_FACE_CONSENT = "onboarding_face_consent"
        private const val KEY_TARGET_SLOT = "onboarding_target_single_slot"
        private const val KEY_PRESERVED_MEMBER_ID = "onboarding_preserved_member_id"
        private const val KEY_PHOTO_SLOTS = "onboarding_photo_slots"
    }

    private val _uiState = MutableStateFlow(OnboardingUiState())
    val uiState: StateFlow<OnboardingUiState> = _uiState.asStateFlow()

    private var boundUserId: String? = null
    private var _uploadManager: ProfilePhotoUploadManager? = null
    private var slotObserverJob: kotlinx.coroutines.Job? = null

    private fun saveUiStateToHandle(state: OnboardingUiState) {
        if (state.userId.isBlank()) return
        savedStateHandle[KEY_USER_ID] = state.userId
        savedStateHandle[KEY_STEP] = state.currentStep
        savedStateHandle[KEY_FULL_NAME] = state.fullName
        savedStateHandle[KEY_BIRTH_DAY] = state.birthDay
        savedStateHandle[KEY_BIRTH_MONTH] = state.birthMonth
        savedStateHandle[KEY_BIRTH_YEAR] = state.birthYear
        savedStateHandle[KEY_GENDER] = state.gender
        savedStateHandle[KEY_STATE] = state.selectedState
        savedStateHandle[KEY_CITY] = state.city
        savedStateHandle[KEY_BIO] = state.bio
        savedStateHandle[KEY_HOBBIES] = ArrayList(state.selectedHobbies)
        savedStateHandle[KEY_DATING_PREF] = state.datingPreference
        savedStateHandle[KEY_MOBILE] = state.mobileNumber
        savedStateHandle[KEY_MOBILE_CONFIRMED] = state.isMobileConfirmed
        savedStateHandle[KEY_RULES_ACCEPTED] = state.hasAcceptedRules
        savedStateHandle[KEY_FACE_STATUS] = state.faceVerificationStatus
        savedStateHandle[KEY_FACE_METHOD] = state.faceVerificationMethod
        savedStateHandle[KEY_FACE_REASON] = state.faceVerificationReason
        savedStateHandle[KEY_FACE_ATTEMPTS] = state.faceVerificationAttempts
        savedStateHandle[KEY_FACE_CONSENT] = state.faceVerificationConsentGiven
        savedStateHandle[KEY_TARGET_SLOT] = state.targetSingleSlotIndex
        savedStateHandle[KEY_PRESERVED_MEMBER_ID] = state.preservedMemberId
    }

    private fun clearSavedHandle() {
        listOf(
            KEY_USER_ID, KEY_STEP, KEY_FULL_NAME, KEY_BIRTH_DAY, KEY_BIRTH_MONTH, KEY_BIRTH_YEAR,
            KEY_GENDER, KEY_STATE, KEY_CITY, KEY_BIO, KEY_HOBBIES, KEY_DATING_PREF,
            KEY_MOBILE, KEY_MOBILE_CONFIRMED, KEY_RULES_ACCEPTED,
            KEY_FACE_STATUS, KEY_FACE_METHOD, KEY_FACE_REASON, KEY_FACE_ATTEMPTS, KEY_FACE_CONSENT,
            KEY_TARGET_SLOT, KEY_PRESERVED_MEMBER_ID, KEY_PHOTO_SLOTS
        ).forEach { savedStateHandle.remove<Any>(it) }
    }

    private fun observeSlotsForSavedState(manager: ProfilePhotoUploadManager) {
        slotObserverJob?.cancel()
        slotObserverJob = viewModelScope.launch {
            manager.slots.collect { slots ->
                val serialized = ArrayList<String>(ProfilePhotoUploadManager.MAX_SLOTS)
                for (i in 0 until ProfilePhotoUploadManager.MAX_SLOTS) {
                    val entry = when (val s = slots.getOrElse(i) { PhotoSlotState.Empty }) {
                        is PhotoSlotState.Success -> "R|${s.remoteUrl}"
                        is PhotoSlotState.Uploading -> "L|${s.uri}"
                        is PhotoSlotState.Selected -> "L|${s.uri}"
                        is PhotoSlotState.Failed -> if (!s.cachedRemoteUrl.isNullOrBlank()) {
                            "R|${s.cachedRemoteUrl}"
                        } else {
                            "L|${s.uri}"
                        }
                        is PhotoSlotState.Empty -> ""
                    }
                    serialized.add(entry)
                }
                savedStateHandle[KEY_PHOTO_SLOTS] = serialized
            }
        }
    }

    private fun restoreSlotsFromSavedState(
        manager: ProfilePhotoUploadManager,
        appContext: Context,
        userId: String
    ) {
        val saved = savedStateHandle.get<ArrayList<String>>(KEY_PHOTO_SLOTS) ?: return
        val remoteUrls = MutableList(ProfilePhotoUploadManager.MAX_SLOTS) { "" }
        val localRestores = mutableListOf<Pair<Int, Uri>>()
        for (i in 0 until minOf(saved.size, ProfilePhotoUploadManager.MAX_SLOTS)) {
            val raw = saved[i]
            when {
                raw.startsWith("R|") -> remoteUrls[i] = raw.removePrefix("R|")
                raw.startsWith("L|") -> {
                    val uriStr = raw.removePrefix("L|")
                    if (uriStr.isNotBlank()) {
                        localRestores.add(i to Uri.parse(uriStr))
                    }
                }
            }
        }
        if (remoteUrls.any { it.isNotBlank() }) {
            manager.initializeFromExisting(remoteUrls)
        }
        localRestores.forEach { (idx, uri) ->
            manager.onSinglePhotoSelected(appContext, idx, uri, userId)
        }
    }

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
        observeSlotsForSavedState(manager)
        return manager
    }

    /**
     * Binds onboarding state for a specific authenticated UID.
     * - If SavedStateHandle already holds state for this exact UID (e.g. after OS process death
     *   during Photo Picker), restores step, form fields, target slot index, and staged photos!
     * - On first bind for a new UID: initializes form fields and initial step from server profile.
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
            _uploadManager?.reset()
            _uploadManager = manager

            val savedUid = savedStateHandle.get<String>(KEY_USER_ID)
            if (savedUid == userId) {
                // Process-death recovery for the exact same authenticated user!
                if (!initialProfile?.profilePhotoUrls.isNullOrEmpty()) {
                    manager.initializeFromExisting(initialProfile!!.profilePhotoUrls)
                }
                restoreSlotsFromSavedState(manager, appContext, userId)
                observeSlotsForSavedState(manager)

                val restoredState = OnboardingUiState(
                    userId = userId,
                    currentStep = (savedStateHandle.get<Int>(KEY_STEP) ?: 1).coerceIn(1, 5),
                    fullName = savedStateHandle.get<String>(KEY_FULL_NAME) ?: initialProfile?.displayName.orEmpty(),
                    birthDay = savedStateHandle.get<String>(KEY_BIRTH_DAY) ?: "",
                    birthMonth = savedStateHandle.get<String>(KEY_BIRTH_MONTH) ?: "",
                    birthYear = savedStateHandle.get<String>(KEY_BIRTH_YEAR) ?: "",
                    gender = savedStateHandle.get<String>(KEY_GENDER) ?: initialProfile?.gender.orEmpty(),
                    selectedState = savedStateHandle.get<String>(KEY_STATE) ?: initialProfile?.state.orEmpty(),
                    city = savedStateHandle.get<String>(KEY_CITY) ?: initialProfile?.city.orEmpty(),
                    bio = savedStateHandle.get<String>(KEY_BIO) ?: initialProfile?.bio.orEmpty(),
                    selectedHobbies = savedStateHandle.get<ArrayList<String>>(KEY_HOBBIES)?.toSet()
                        ?: initialProfile?.interests?.toSet().orEmpty(),
                    datingPreference = com.example.util.GenderDiscoveryPolicy.normalizeLookingForOption(
                        savedStateHandle.get<String>(KEY_DATING_PREF)
                            ?: initialProfile?.datingPreference
                    ),
                    mobileNumber = savedStateHandle.get<String>(KEY_MOBILE) ?: initialProfile?.maskedMobileNumber.orEmpty(),
                    isMobileConfirmed = savedStateHandle.get<Boolean>(KEY_MOBILE_CONFIRMED) ?: false,
                    hasAcceptedRules = savedStateHandle.get<Boolean>(KEY_RULES_ACCEPTED) ?: false,
                    faceVerificationStatus = savedStateHandle.get<String>(KEY_FACE_STATUS)
                        ?: initialProfile?.faceVerificationStatus.orEmpty().ifBlank { "not_started" },
                    faceVerificationMethod = savedStateHandle.get<String>(KEY_FACE_METHOD)
                        ?: initialProfile?.faceVerificationMethod.orEmpty(),
                    faceVerificationReason = savedStateHandle.get<String>(KEY_FACE_REASON)
                        ?: initialProfile?.faceVerificationReason.orEmpty(),
                    faceVerificationAttempts = savedStateHandle.get<Int>(KEY_FACE_ATTEMPTS)
                        ?: initialProfile?.faceVerificationAttempts ?: 0,
                    faceVerificationConsentGiven = savedStateHandle.get<Boolean>(KEY_FACE_CONSENT)
                        ?: (initialProfile?.faceVerificationConsentAt != null),
                    targetSingleSlotIndex = savedStateHandle.get<Int>(KEY_TARGET_SLOT) ?: -1,
                    preservedMemberId = (savedStateHandle.get<String>(KEY_PRESERVED_MEMBER_ID) ?: "")
                        .ifBlank { initialProfile?.effectiveMemberId.orEmpty() },
                    baseProfile = initialProfile
                )
                _uiState.value = restoredState
                saveUiStateToHandle(restoredState)
                return manager
            }

            if (!initialProfile?.profilePhotoUrls.isNullOrEmpty()) {
                manager.initializeFromExisting(initialProfile!!.profilePhotoUrls)
            }
            observeSlotsForSavedState(manager)

            val (initialDay, initialMonth, initialYear) = UserProfileParser.extractDobParts(initialProfile)
            val existingValidMobile = initialProfile?.maskedMobileNumber?.trim()
                ?.matches(Regex("^[6-9][0-9]{9}$")) == true
            val initialMobileConfirmed = initialProfile?.mobileConfirmationStatus == "in_app_confirmed" ||
                initialProfile?.isMobileVerified == true ||
                (existingValidMobile && initialProfile?.profileCompleted == true)

            val freshState = OnboardingUiState(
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
                datingPreference = com.example.util.GenderDiscoveryPolicy.normalizeLookingForOption(
                    initialProfile?.datingPreference
                ),
                mobileNumber = initialProfile?.maskedMobileNumber ?: "",
                isMobileConfirmed = initialMobileConfirmed,
                hasAcceptedRules = initialProfile?.rulesAccepted ?: false,
                faceVerificationStatus = initialProfile?.faceVerificationStatus?.ifBlank { "not_started" } ?: "not_started",
                faceVerificationMethod = initialProfile?.faceVerificationMethod ?: "",
                faceVerificationReason = initialProfile?.faceVerificationReason ?: "",
                faceVerificationAttempts = initialProfile?.faceVerificationAttempts ?: 0,
                faceVerificationConsentGiven = initialProfile?.faceVerificationConsentAt != null,
                targetSingleSlotIndex = -1,
                preservedMemberId = initialProfile?.effectiveMemberId.orEmpty(),
                baseProfile = initialProfile
            )
            _uiState.value = freshState
            saveUiStateToHandle(freshState)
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
                ).also { saveUiStateToHandle(it) }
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
            val savedUid = savedStateHandle.get<String>(KEY_USER_ID)
            if (savedUid == userId) {
                val restored = OnboardingUiState(
                    userId = userId,
                    currentStep = (savedStateHandle.get<Int>(KEY_STEP) ?: 1).coerceIn(1, 5),
                    fullName = savedStateHandle.get<String>(KEY_FULL_NAME) ?: initialProfile?.displayName.orEmpty(),
                    birthDay = savedStateHandle.get<String>(KEY_BIRTH_DAY) ?: "",
                    birthMonth = savedStateHandle.get<String>(KEY_BIRTH_MONTH) ?: "",
                    birthYear = savedStateHandle.get<String>(KEY_BIRTH_YEAR) ?: "",
                    gender = savedStateHandle.get<String>(KEY_GENDER) ?: initialProfile?.gender.orEmpty(),
                    selectedState = savedStateHandle.get<String>(KEY_STATE) ?: initialProfile?.state.orEmpty(),
                    city = savedStateHandle.get<String>(KEY_CITY) ?: initialProfile?.city.orEmpty(),
                    bio = savedStateHandle.get<String>(KEY_BIO) ?: initialProfile?.bio.orEmpty(),
                    selectedHobbies = savedStateHandle.get<ArrayList<String>>(KEY_HOBBIES)?.toSet()
                        ?: initialProfile?.interests?.toSet().orEmpty(),
                    datingPreference = com.example.util.GenderDiscoveryPolicy.normalizeLookingForOption(
                        savedStateHandle.get<String>(KEY_DATING_PREF)
                            ?: initialProfile?.datingPreference
                    ),
                    mobileNumber = savedStateHandle.get<String>(KEY_MOBILE) ?: initialProfile?.maskedMobileNumber.orEmpty(),
                    isMobileConfirmed = savedStateHandle.get<Boolean>(KEY_MOBILE_CONFIRMED) ?: false,
                    hasAcceptedRules = savedStateHandle.get<Boolean>(KEY_RULES_ACCEPTED) ?: false,
                    targetSingleSlotIndex = savedStateHandle.get<Int>(KEY_TARGET_SLOT) ?: -1,
                    preservedMemberId = (savedStateHandle.get<String>(KEY_PRESERVED_MEMBER_ID) ?: "")
                        .ifBlank { initialProfile?.effectiveMemberId.orEmpty() },
                    baseProfile = initialProfile
                )
                _uiState.value = restored
                return
            }

            if (!initialProfile?.profilePhotoUrls.isNullOrEmpty()) {
                uploadManager.initializeFromExisting(initialProfile!!.profilePhotoUrls)
            }
            val (initialDay, initialMonth, initialYear) = UserProfileParser.extractDobParts(initialProfile)
            val fresh = OnboardingUiState(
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
                datingPreference = com.example.util.GenderDiscoveryPolicy.normalizeLookingForOption(
                    initialProfile?.datingPreference
                ),
                mobileNumber = initialProfile?.maskedMobileNumber ?: "",
                isMobileConfirmed = initialProfile?.mobileConfirmationStatus == "in_app_confirmed" ||
                    initialProfile?.isMobileVerified == true,
                hasAcceptedRules = initialProfile?.rulesAccepted ?: false,
                preservedMemberId = initialProfile?.effectiveMemberId.orEmpty(),
                baseProfile = initialProfile
            )
            _uiState.value = fresh
            saveUiStateToHandle(fresh)
        } else if (initialProfile != null) {
            if (initialProfile.profilePhotoUrls.isNotEmpty()) {
                uploadManager.initializeFromExisting(initialProfile.profilePhotoUrls)
            }
            _uiState.update { cur ->
                cur.copy(
                    preservedMemberId = cur.preservedMemberId.ifBlank { initialProfile.effectiveMemberId },
                    baseProfile = cur.baseProfile ?: initialProfile
                ).also { saveUiStateToHandle(it) }
            }
        }
    }

    private inline fun mutateAndPersist(crossinline transform: (OnboardingUiState) -> OnboardingUiState) {
        _uiState.update { cur ->
            transform(cur).also { saveUiStateToHandle(it) }
        }
    }

    fun setCurrentStep(step: Int) {
        mutateAndPersist { it.copy(currentStep = step.coerceIn(1, 5), errorMessage = null) }
    }

    fun updateFullName(value: String) {
        mutateAndPersist { it.copy(fullName = value, errorMessage = null) }
    }

    fun updateBirthDay(value: String) {
        val digits = value.filter { it.isDigit() }.take(2)
        mutateAndPersist { it.copy(birthDay = digits, errorMessage = null) }
    }

    fun updateBirthMonth(value: String) {
        val digits = value.filter { it.isDigit() }.take(2)
        mutateAndPersist { it.copy(birthMonth = digits, errorMessage = null) }
    }

    fun updateBirthYear(value: String) {
        val digits = value.filter { it.isDigit() }.take(4)
        mutateAndPersist { it.copy(birthYear = digits, errorMessage = null) }
    }

    fun updateBirthDate(day: String, month: String, year: String) {
        mutateAndPersist {
            it.copy(
                birthDay = day.filter { c -> c.isDigit() }.take(2),
                birthMonth = month.filter { c -> c.isDigit() }.take(2),
                birthYear = year.filter { c -> c.isDigit() }.take(4),
                errorMessage = null
            )
        }
    }

    fun updateGender(value: String) {
        mutateAndPersist { it.copy(gender = value, errorMessage = null) }
    }

    fun updateDatingPreference(value: String) {
        val normalized = com.example.util.GenderDiscoveryPolicy.normalizeLookingForOption(value)
        mutateAndPersist { it.copy(datingPreference = normalized, errorMessage = null) }
    }

    fun updateSelectedState(value: String) {
        mutateAndPersist { it.copy(selectedState = value, errorMessage = null) }
    }

    fun updateCity(value: String) {
        mutateAndPersist { it.copy(city = value, errorMessage = null) }
    }

    fun updateBio(value: String) {
        mutateAndPersist { it.copy(bio = value, errorMessage = null) }
    }

    fun toggleHobby(hobby: String) {
        mutateAndPersist { cur ->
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
            mutateAndPersist { cur ->
                cur.copy(
                    mobileNumber = value,
                    isMobileConfirmed = if (value != cur.mobileNumber) false else cur.isMobileConfirmed,
                    errorMessage = null
                )
            }
        }
    }

    fun setMobileConfirmed(confirmed: Boolean) {
        mutateAndPersist { it.copy(isMobileConfirmed = confirmed, errorMessage = null) }
    }

    fun setHasAcceptedRules(accepted: Boolean) {
        mutateAndPersist { it.copy(hasAcceptedRules = accepted, errorMessage = null) }
    }

    fun updateFaceVerification(
        status: String,
        method: String,
        reason: String,
        attempts: Int,
        consentGiven: Boolean
    ) {
        mutateAndPersist {
            it.copy(
                faceVerificationStatus = status,
                faceVerificationMethod = method,
                faceVerificationReason = reason,
                faceVerificationAttempts = attempts,
                faceVerificationConsentGiven = consentGiven || it.faceVerificationConsentGiven,
                errorMessage = null
            )
        }
    }

    fun setTargetSingleSlotIndex(index: Int) {
        mutateAndPersist { it.copy(targetSingleSlotIndex = index) }
    }

    fun consumeTargetSingleSlotIndex(): Int {
        val idx = _uiState.value.targetSingleSlotIndex
        mutateAndPersist { it.copy(targetSingleSlotIndex = -1) }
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
        slotObserverJob?.cancel()
        slotObserverJob = null
        _uploadManager?.reset()
        _uploadManager = null
        clearSavedHandle()
        _uiState.value = OnboardingUiState()
    }

    override fun onCleared() {
        super.onCleared()
        slotObserverJob?.cancel()
        _uploadManager?.reset()
    }
}
