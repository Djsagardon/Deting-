package com.example.ads

import android.app.Activity
import android.util.Log
import com.google.android.ump.ConsentInformation
import com.google.android.ump.ConsentRequestParameters
import com.google.android.ump.UserMessagingPlatform
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Google User Messaging Platform (UMP) consent manager.
 *
 * Updates consent information on every app launch, displays the consent form only when required,
 * exposes privacy-options availability for Settings, and strictly gates production ad requests on
 * UMP consent.
 *
 * When running strictly with Google's official sample Test App ID and official Test Ad Unit IDs,
 * UMP may return an error (for example, "no form(s) configured for the input app ID") because
 * Google's public sample App ID has no publisher GDPR form. In that specific test-only case,
 * we fall back to non-personalized (`npa=1`) test ad requests so testing is never deadlocked.
 */
object ConsentManager {
    private const val TAG = "BondlyConsent"

    private val isGatherInProgress = AtomicBoolean(false)

    private val _canRequestAds = MutableStateFlow(false)
    val canRequestAds: StateFlow<Boolean> = _canRequestAds.asStateFlow()

    private val _useNonPersonalizedAds = MutableStateFlow(false)
    val useNonPersonalizedAds: StateFlow<Boolean> = _useNonPersonalizedAds.asStateFlow()

    private val _isPrivacyOptionsRequired = MutableStateFlow(false)
    val isPrivacyOptionsRequired: StateFlow<Boolean> = _isPrivacyOptionsRequired.asStateFlow()

    private val _isConsentFormShowing = MutableStateFlow(false)
    val isConsentFormShowing: StateFlow<Boolean> = _isConsentFormShowing.asStateFlow()

    private val _consentStatusLabel = MutableStateFlow("Checking privacy preferences...")
    val consentStatusLabel: StateFlow<String> = _consentStatusLabel.asStateFlow()

    private val _lastConsentError = MutableStateFlow<String?>(null)
    val lastConsentError: StateFlow<String?> = _lastConsentError.asStateFlow()

    fun gatherConsent(
        activity: Activity,
        onConsentGatheringComplete: (canRequestAds: Boolean) -> Unit
    ) {
        val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
        val cachedAllowed = updateStateFromInfo(consentInfo, umpHadError = false, errorSummary = null)

        // Google UMP guidance: if cached consent already allows ads, start SDK init + preload
        // immediately in parallel with requestConsentInfoUpdate() so cold-start App Open Ads
        // are not delayed behind the UMP network round-trip.
        if (cachedAllowed) {
            onConsentGatheringComplete(true)
        }

        if (!isGatherInProgress.compareAndSet(false, true)) {
            Log.d(TAG, "UMP consent gather already in progress; reusing current canRequestAds=${_canRequestAds.value}.")
            if (!cachedAllowed) {
                onConsentGatheringComplete(_canRequestAds.value)
            }
            return
        }

        Log.i(
            TAG,
            "UMP requestConsentInfoUpdate started (officialTestAppId=${AdConfig.isUsingOfficialTestAppId}, currentStatus=${statusName(consentInfo.consentStatus)}, cachedCanRequestAds=${consentInfo.canRequestAds()})."
        )

        val params = ConsentRequestParameters.Builder()
            .setTagForUnderAgeOfConsent(false)
            .build()

        consentInfo.requestConsentInfoUpdate(
            activity,
            params,
            {
                Log.i(
                    TAG,
                    "UMP requestConsentInfoUpdate succeeded (status=${statusName(consentInfo.consentStatus)}, formAvailable=${consentInfo.isConsentFormAvailable}, canRequestAds=${consentInfo.canRequestAds()})."
                )
                if (activity.isFinishing || activity.isDestroyed) {
                    isGatherInProgress.set(false)
                    val allowed = updateStateFromInfo(consentInfo, umpHadError = false, errorSummary = null)
                    onConsentGatheringComplete(allowed)
                    return@requestConsentInfoUpdate
                }
                if (consentInfo.consentStatus == ConsentInformation.ConsentStatus.REQUIRED &&
                    consentInfo.isConsentFormAvailable
                ) {
                    _isConsentFormShowing.value = true
                }
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { loadAndShowError ->
                    _isConsentFormShowing.value = false
                    val errText = if (loadAndShowError != null) {
                        "UMP form error (${loadAndShowError.errorCode}): ${loadAndShowError.message}"
                    } else null
                    if (errText != null) {
                        Log.w(TAG, errText)
                    } else {
                        Log.i(TAG, "UMP loadAndShowConsentFormIfRequired completed cleanly.")
                    }
                    isGatherInProgress.set(false)
                    val allowed = updateStateFromInfo(
                        consentInfo,
                        umpHadError = loadAndShowError != null,
                        errorSummary = errText
                    )
                    onConsentGatheringComplete(allowed)
                }
            },
            { requestError ->
                _isConsentFormShowing.value = false
                val errText = "UMP update failed (${requestError.errorCode}): ${requestError.message}"
                Log.w(TAG, errText)
                isGatherInProgress.set(false)
                val allowed = updateStateFromInfo(
                    consentInfo,
                    umpHadError = true,
                    errorSummary = errText
                )
                onConsentGatheringComplete(allowed)
            }
        )
    }

    fun showPrivacyOptionsForm(
        activity: Activity,
        onDismissed: (errorMessage: String?) -> Unit = {}
    ) {
        if (activity.isFinishing || activity.isDestroyed) {
            onDismissed("Screen is no longer active.")
            return
        }
        try {
            Log.i(TAG, "Opening UMP privacy options form.")
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
                val errText = if (formError != null) {
                    "Privacy options form error (${formError.errorCode}): ${formError.message}"
                } else null
                updateStateFromInfo(
                    consentInfo,
                    umpHadError = formError != null,
                    errorSummary = errText
                )
                if (errText != null) {
                    Log.w(TAG, errText)
                    onDismissed(formError?.message ?: errText)
                } else {
                    Log.i(TAG, "Privacy options form dismissed cleanly.")
                    onDismissed(null)
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Unable to open privacy options form: ${e.message}", e)
            onDismissed("Privacy options are not currently available.")
        }
    }

    private fun updateStateFromInfo(
        consentInfo: ConsentInformation,
        umpHadError: Boolean,
        errorSummary: String?
    ): Boolean {
        val umpAllowed = consentInfo.canRequestAds()
        val allowTestFallback = AdConfig.shouldAllowNonPersonalizedTestFallback(
            umpCanRequestAds = umpAllowed,
            isOfficialTestAppId = AdConfig.isUsingOfficialTestAppId,
            isOfficialTestAdUnits = AdConfig.isUsingOfficialTestAdUnits,
            umpHadError = umpHadError
        )
        val effectiveAllowed = umpAllowed || allowTestFallback
        _canRequestAds.value = effectiveAllowed
        _useNonPersonalizedAds.value = allowTestFallback
        _lastConsentError.value = errorSummary

        val required = consentInfo.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        _isPrivacyOptionsRequired.value = required

        if (allowTestFallback) {
            Log.w(
                TAG,
                "UMP did not return consent for Google's sample test App ID. Allowing non-personalized official test ads (npa=1) for testing only. Production IDs remain strictly gated."
            )
            _consentStatusLabel.value = "Test mode active (non-personalized test ads; UMP form unavailable on sample App ID)"
        } else {
            _consentStatusLabel.value = when (consentInfo.consentStatus) {
                ConsentInformation.ConsentStatus.OBTAINED -> "Consent obtained"
                ConsentInformation.ConsentStatus.NOT_REQUIRED -> "No consent form required in your region"
                ConsentInformation.ConsentStatus.REQUIRED -> "Privacy consent required"
                else -> if (effectiveAllowed) "Ready" else "Consent status unavailable"
            }
        }

        Log.d(
            TAG,
            "Consent state updated: status=${statusName(consentInfo.consentStatus)}, umpCanRequestAds=$umpAllowed, testNpaFallback=$allowTestFallback, effectiveCanRequestAds=$effectiveAllowed, privacyOptionsRequired=$required."
        )
        return effectiveAllowed
    }

    private fun statusName(status: Int): String = when (status) {
        ConsentInformation.ConsentStatus.OBTAINED -> "OBTAINED"
        ConsentInformation.ConsentStatus.NOT_REQUIRED -> "NOT_REQUIRED"
        ConsentInformation.ConsentStatus.REQUIRED -> "REQUIRED"
        ConsentInformation.ConsentStatus.UNKNOWN -> "UNKNOWN"
        else -> "CODE_$status"
    }
}
