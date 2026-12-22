package com.example.ads

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reusable, lifecycle-safe Google Mobile Ads manager for Bondly.
 *
 * Guarantees:
 * - Mobile Ads SDK is initialized strictly ONCE, and ONLY after UMP consent conditions are met.
 * - Never blocks chat entry, calls, login, or onboarding if ads fail or are unavailable.
 * - Never displays multiple full-screen ads simultaneously.
 * - Applies configurable frequency cap & cooldown to Interstitial Ads.
 * - Grants Rewarded Ad rewards strictly inside `onUserEarnedReward`, deduplicated per ad view.
 * - Test Mode reward callbacks are isolated in-memory and NEVER modify production Bcoin balances.
 */
object BondlyAdManager {
    private const val TAG = "BondlyAdManager"

    private val isSdkInitStarted = AtomicBoolean(false)
    private val isSdkReady = AtomicBoolean(false)
    private val isInterstitialLoading = AtomicBoolean(false)
    private val isRewardedLoading = AtomicBoolean(false)

    private val frequencyTracker = InterstitialFrequencyTracker()
    private val rewardDeduplicator = RewardCallbackDeduplicator()

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var loadedInterstitial: InterstitialAd? = null

    @Volatile
    private var loadedRewarded: RewardedAd? = null

    private val _isSdkInitialized = MutableStateFlow(false)
    val isSdkInitialized: StateFlow<Boolean> = _isSdkInitialized.asStateFlow()

    private val _isAdCurrentlyShowing = MutableStateFlow(false)
    val isAdCurrentlyShowing: StateFlow<Boolean> = _isAdCurrentlyShowing.asStateFlow()

    private val _interstitialState = MutableStateFlow<AdLoadState>(AdLoadState.Idle)
    val interstitialState: StateFlow<AdLoadState> = _interstitialState.asStateFlow()

    private val _rewardedState = MutableStateFlow<AdLoadState>(AdLoadState.Idle)
    val rewardedState: StateFlow<AdLoadState> = _rewardedState.asStateFlow()

    private val _testRewardEvents = MutableStateFlow<List<TestRewardEvent>>(emptyList())
    val testRewardEvents: StateFlow<List<TestRewardEvent>> = _testRewardEvents.asStateFlow()

    private val _lastRewardFeedback = MutableStateFlow<RewardUiFeedback?>(null)
    val lastRewardFeedback: StateFlow<RewardUiFeedback?> = _lastRewardFeedback.asStateFlow()

    private var lastSimulatedSessionId: String? = null

    /**
     * Call from MainActivity.onCreate on every launch.
     * Gathers/updates UMP consent first and only initializes Mobile Ads once consent allows.
     */
    fun initializeAndGatherConsent(activity: Activity) {
        val ctx = activity.applicationContext
        appContext = ctx
        ConsentManager.gatherConsent(activity) { canRequestAds ->
            if (canRequestAds) {
                initializeMobileAdsOnce(ctx)
            } else {
                Log.d(TAG, "Ad requests deferred until consent requirements are satisfied.")
            }
        }
    }

    /**
     * Safe to invoke after user updates Privacy Options in Settings.
     */
    fun onConsentUpdated(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        if (ConsentManager.canRequestAds.value) {
            initializeMobileAdsOnce(ctx)
        }
    }

    private fun initializeMobileAdsOnce(context: Context) {
        if (!isSdkInitStarted.compareAndSet(false, true)) {
            if (isSdkReady.get()) {
                preloadInterstitial(context)
                preloadRewarded(context)
            }
            return
        }

        try {
            MobileAds.initialize(context) {
                isSdkReady.set(true)
                _isSdkInitialized.value = true
                Log.d(TAG, "Mobile Ads SDK initialized (testMode=${AdConfig.isTestMode}).")
                preloadInterstitial(context)
                preloadRewarded(context)
            }
        } catch (e: Exception) {
            isSdkInitStarted.set(false)
            Log.w(TAG, "Mobile Ads SDK initialization failed: ${e.message}")
        }
    }

    fun preloadInterstitial(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: return
        if (!ConsentManager.canRequestAds.value || !isSdkReady.get()) return
        if (loadedInterstitial != null || !isInterstitialLoading.compareAndSet(false, true)) return

        _interstitialState.value = AdLoadState.Loading
        try {
            InterstitialAd.load(
                ctx,
                AdConfig.interstitialAdUnitId,
                AdRequest.Builder().build(),
                object : InterstitialAdLoadCallback() {
                    override fun onAdLoaded(ad: InterstitialAd) {
                        isInterstitialLoading.set(false)
                        loadedInterstitial = ad
                        _interstitialState.value = AdLoadState.Ready
                        Log.d(TAG, "Interstitial test ad preloaded.")
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        isInterstitialLoading.set(false)
                        loadedInterstitial = null
                        _interstitialState.value = AdLoadState.Failed(error.message)
                        Log.w(TAG, "Interstitial failed to load (${error.code}): ${error.message}")
                    }
                }
            )
        } catch (e: Exception) {
            isInterstitialLoading.set(false)
            loadedInterstitial = null
            _interstitialState.value = AdLoadState.Failed(e.message ?: "Load failed")
        }
    }

    fun preloadRewarded(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: return
        if (!ConsentManager.canRequestAds.value || !isSdkReady.get()) return
        if (loadedRewarded != null || !isRewardedLoading.compareAndSet(false, true)) return

        _rewardedState.value = AdLoadState.Loading
        try {
            RewardedAd.load(
                ctx,
                AdConfig.rewardedAdUnitId,
                AdRequest.Builder().build(),
                object : RewardedAdLoadCallback() {
                    override fun onAdLoaded(ad: RewardedAd) {
                        isRewardedLoading.set(false)
                        loadedRewarded = ad
                        _rewardedState.value = AdLoadState.Ready
                        Log.d(TAG, "Rewarded test ad preloaded.")
                    }

                    override fun onAdFailedToLoad(error: LoadAdError) {
                        isRewardedLoading.set(false)
                        loadedRewarded = null
                        _rewardedState.value = AdLoadState.Failed(error.message)
                        Log.w(TAG, "Rewarded ad failed to load (${error.code}): ${error.message}")
                    }
                }
            )
        } catch (e: Exception) {
            isRewardedLoading.set(false)
            loadedRewarded = null
            _rewardedState.value = AdLoadState.Failed(e.message ?: "Load failed")
        }
    }

    /**
     * Attempts to show a preloaded Interstitial Ad when opening a conversation.
     * NEVER blocks chat entry: if unavailable, capped, cooling down, or failed, `onProceed` runs immediately.
     * Guarantees `onProceed` runs strictly once.
     */
    fun showChatOpenInterstitial(
        activity: Activity?,
        isCallActive: Boolean,
        isImportantFlowActive: Boolean,
        onProceed: () -> Unit
    ) {
        val proceedOnce = AtomicBoolean(false)
        fun safeProceed() {
            if (proceedOnce.compareAndSet(false, true)) {
                onProceed()
            }
        }

        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            safeProceed()
            return
        }

        if (!ConsentManager.canRequestAds.value) {
            safeProceed()
            return
        }

        val nowMs = System.currentTimeMillis()
        if (!frequencyTracker.canShow(
                nowMs = nowMs,
                isAdShowing = _isAdCurrentlyShowing.value,
                isCallActive = isCallActive,
                isImportantFlowActive = isImportantFlowActive
            )
        ) {
            preloadInterstitial(activity.applicationContext)
            safeProceed()
            return
        }

        val ad = loadedInterstitial
        if (ad == null) {
            preloadInterstitial(activity.applicationContext)
            safeProceed()
            return
        }

        loadedInterstitial = null
        _interstitialState.value = AdLoadState.Idle
        _isAdCurrentlyShowing.value = true

        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {
                frequencyTracker.markShown(System.currentTimeMillis())
            }

            override fun onAdDismissedFullScreenContent() {
                _isAdCurrentlyShowing.value = false
                preloadInterstitial(activity.applicationContext)
                safeProceed()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                Log.w(TAG, "Interstitial failed to show (${adError.code}): ${adError.message}")
                _isAdCurrentlyShowing.value = false
                preloadInterstitial(activity.applicationContext)
                safeProceed()
            }
        }

        try {
            ad.show(activity)
        } catch (e: Exception) {
            Log.w(TAG, "Interstitial show exception: ${e.message}")
            _isAdCurrentlyShowing.value = false
            preloadInterstitial(activity.applicationContext)
            safeProceed()
        }
    }

    /**
     * Shows a Rewarded Video Ad strictly upon explicit user tap.
     * Grants reward ONLY inside Google's `OnUserEarnedRewardListener` callback, deduplicated per session.
     * While in Test Mode, rewards are recorded strictly in-memory and NEVER modify real Firestore Bcoin balances.
     */
    fun showRewardedAd(activity: Activity?) {
        if (_isAdCurrentlyShowing.value) {
            return
        }
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable("Screen is unavailable. Please try again.")
            return
        }
        if (!ConsentManager.canRequestAds.value) {
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable("Please complete privacy consent before loading ads.")
            return
        }

        val ad = loadedRewarded
        if (ad == null) {
            preloadRewarded(activity.applicationContext)
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                "Rewarded video ad is still loading. Please try again in a moment."
            )
            return
        }

        val presentationToken = UUID.randomUUID().toString()
        val rewardEarned = AtomicBoolean(false)

        loadedRewarded = null
        _rewardedState.value = AdLoadState.Idle
        _isAdCurrentlyShowing.value = true

        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                _isAdCurrentlyShowing.value = false
                if (!rewardEarned.get()) {
                    _lastRewardFeedback.value = RewardUiFeedback.DismissedIncomplete
                }
                preloadRewarded(activity.applicationContext)
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                Log.w(TAG, "Rewarded ad failed to show (${adError.code}): ${adError.message}")
                _isAdCurrentlyShowing.value = false
                _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                    "Video ad could not be displayed. No reward was granted."
                )
                preloadRewarded(activity.applicationContext)
            }
        }

        try {
            ad.show(activity) { rewardItem ->
                rewardEarned.set(true)
                handleEarnedRewardCallback(
                    sessionToken = presentationToken,
                    amount = rewardItem.amount.coerceAtLeast(1),
                    type = rewardItem.type.ifBlank { AdConfig.DEFAULT_TEST_REWARD_TYPE },
                    sourceLabel = "Google Rewarded Test Ad",
                    isSimulated = false
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Rewarded show exception: ${e.message}")
            _isAdCurrentlyShowing.value = false
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                "Video ad could not be displayed. No reward was granted."
            )
            preloadRewarded(activity.applicationContext)
        }
    }

    /**
     * Test Mode ONLY helper to verify the reward callback and duplicate-prevention pipeline
     * without affecting real production Bcoin balances.
     */
    fun triggerTestModeRewardCallback(testDuplicate: Boolean = false) {
        if (!AdConfig.isTestMode) return
        val token = if (testDuplicate && !lastSimulatedSessionId.isNullOrBlank()) {
            lastSimulatedSessionId!!
        } else {
            UUID.randomUUID().toString().also { lastSimulatedSessionId = it }
        }
        handleEarnedRewardCallback(
            sessionToken = token,
            amount = AdConfig.DEFAULT_TEST_REWARD_AMOUNT,
            type = AdConfig.DEFAULT_TEST_REWARD_TYPE,
            sourceLabel = "Simulated Test Callback",
            isSimulated = true
        )
    }

    private fun handleEarnedRewardCallback(
        sessionToken: String,
        amount: Int,
        type: String,
        sourceLabel: String,
        isSimulated: Boolean
    ) {
        if (!rewardDeduplicator.tryClaim(sessionToken)) {
            Log.w(TAG, "Duplicate reward callback ignored for token=$sessionToken")
            _lastRewardFeedback.value = RewardUiFeedback.DuplicateIgnored
            return
        }

        if (AdConfig.isTestMode) {
            val event = TestRewardEvent(
                sessionId = sessionToken.take(8),
                rewardAmount = amount,
                rewardType = type,
                sourceLabel = sourceLabel,
                timestampMs = System.currentTimeMillis()
            )
            _testRewardEvents.value = (listOf(event) + _testRewardEvents.value).take(10)
            _lastRewardFeedback.value = RewardUiFeedback.EarnedTestMode(
                amount = amount,
                rewardType = type,
                isSimulated = isSimulated
            )
        } else {
            // Production credits MUST be verified server-side (AdMob SSV) before touching Firestore wallets.
            Log.i(TAG, "Production reward callback received; awaiting server-side verification.")
        }
    }

    fun clearRewardFeedback() {
        _lastRewardFeedback.value = null
    }

    fun recordCallEnded() {
        frequencyTracker.recordCallEnded(System.currentTimeMillis())
    }

    fun resetSessionState() {
        frequencyTracker.resetSession()
        rewardDeduplicator.reset()
        _lastRewardFeedback.value = null
    }
}

/**
 * Safely unwraps the hosting Activity from a Compose Context.
 */
tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
