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
 * exposes privacy-options availability for Settings, and ensures ads are never requested until
 * required consent conditions are satisfied.
 */
object ConsentManager {
    private const val TAG = "BondlyConsent"

    private val isGatherInProgress = AtomicBoolean(false)

    private val _canRequestAds = MutableStateFlow(false)
    val canRequestAds: StateFlow<Boolean> = _canRequestAds.asStateFlow()

    private val _isPrivacyOptionsRequired = MutableStateFlow(false)
    val isPrivacyOptionsRequired: StateFlow<Boolean> = _isPrivacyOptionsRequired.asStateFlow()

    private val _consentStatusLabel = MutableStateFlow("Checking privacy preferences...")
    val consentStatusLabel: StateFlow<String> = _consentStatusLabel.asStateFlow()

    fun gatherConsent(
        activity: Activity,
        onConsentGatheringComplete: (canRequestAds: Boolean) -> Unit
    ) {
        val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
        // Always reflect currently stored consent immediately so repeated launches respond cleanly
        updateStateFromInfo(consentInfo)

        if (!isGatherInProgress.compareAndSet(false, true)) {
            onConsentGatheringComplete(consentInfo.canRequestAds())
            return
        }

        val params = ConsentRequestParameters.Builder().build()

        consentInfo.requestConsentInfoUpdate(
            activity,
            params,
            {
                if (activity.isFinishing || activity.isDestroyed) {
                    isGatherInProgress.set(false)
                    val allowed = consentInfo.canRequestAds()
                    updateStateFromInfo(consentInfo)
                    onConsentGatheringComplete(allowed)
                    return@requestConsentInfoUpdate
                }
                UserMessagingPlatform.loadAndShowConsentFormIfRequired(activity) { loadAndShowError ->
                    if (loadAndShowError != null) {
                        Log.w(TAG, "Consent form notice (${loadAndShowError.errorCode}): ${loadAndShowError.message}")
                    }
                    isGatherInProgress.set(false)
                    updateStateFromInfo(consentInfo)
                    onConsentGatheringComplete(consentInfo.canRequestAds())
                }
            },
            { requestError ->
                Log.w(TAG, "Consent info update unavailable (${requestError.errorCode}): ${requestError.message}")
                isGatherInProgress.set(false)
                updateStateFromInfo(consentInfo)
                onConsentGatheringComplete(consentInfo.canRequestAds())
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
            UserMessagingPlatform.showPrivacyOptionsForm(activity) { formError ->
                val consentInfo = UserMessagingPlatform.getConsentInformation(activity)
                updateStateFromInfo(consentInfo)
                if (formError != null) {
                    Log.w(TAG, "Privacy options form error (${formError.errorCode}): ${formError.message}")
                    onDismissed(formError.message)
                } else {
                    onDismissed(null)
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to open privacy options form: ${e.message}")
            onDismissed("Privacy options are not currently available.")
        }
    }

    private fun updateStateFromInfo(consentInfo: ConsentInformation) {
        val allowed = consentInfo.canRequestAds()
        _canRequestAds.value = allowed
        val required = consentInfo.privacyOptionsRequirementStatus ==
            ConsentInformation.PrivacyOptionsRequirementStatus.REQUIRED
        _isPrivacyOptionsRequired.value = required
        _consentStatusLabel.value = when (consentInfo.consentStatus) {
            ConsentInformation.ConsentStatus.OBTAINED -> "Consent obtained"
            ConsentInformation.ConsentStatus.NOT_REQUIRED -> "No consent form required in your region"
            ConsentInformation.ConsentStatus.REQUIRED -> "Privacy consent required"
            else -> if (allowed) "Ready" else "Consent status unavailable"
        }
    }
}
