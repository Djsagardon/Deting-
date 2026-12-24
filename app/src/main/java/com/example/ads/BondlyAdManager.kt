package com.example.ads

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reusable, lifecycle-safe Google Mobile Ads manager for Bondly.
 *
 * Guarantees:
 * - Mobile Ads SDK is initialized strictly ONCE (with retry only if a prior init threw), on the main UI thread,
 *   and ONLY after UMP consent conditions are satisfied (or test-only non-personalized fallback for Google's sample App ID).
 * - Every `load` and `show` call executes strictly on Android's main UI thread.
 * - Never blocks chat entry, calls, login, or onboarding if ads fail or are unavailable.
 * - Never displays multiple full-screen ads simultaneously.
 * - Applies configurable frequency cap & cooldown to Interstitial Ads.
 * - Grants Rewarded Ad rewards strictly inside `onUserEarnedReward`, deduplicated per ad view.
 * - Test Mode reward callbacks are isolated in-memory and NEVER modify production Bcoin balances.
 * - Comprehensive diagnostic logging without printing secret values.
 */
object BondlyAdManager {
    private const val TAG = "BondlyAdManager"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val isSdkInitStarted = AtomicBoolean(false)
    private val isSdkReady = AtomicBoolean(false)
    private val isInterstitialLoading = AtomicBoolean(false)
    private val isRewardedLoading = AtomicBoolean(false)
    private val pendingShowRewarded = AtomicBoolean(false)

    private const val MAX_RETRY_ATTEMPTS = 3
    private val RETRY_DELAYS_MS = longArrayOf(30_000L, 60_000L, 120_000L)

    private val frequencyTracker = InterstitialFrequencyTracker()
    private val rewardDeduplicator = RewardCallbackDeduplicator()

    @Volatile
    private var interstitialRetryAttempt = 0
    @Volatile
    private var rewardedRetryAttempt = 0
    private var interstitialRetryRunnable: Runnable? = null
    private var rewardedRetryRunnable: Runnable? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var pendingRewardedActivityRef: WeakReference<Activity>? = null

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

    private fun runOnMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private fun buildAdRequest(): AdRequest {
        val builder = AdRequest.Builder()
        if (ConsentManager.useNonPersonalizedAds.value) {
            val extras = Bundle().apply { putString("npa", "1") }
            builder.addNetworkExtrasBundle(AdMobAdapter::class.java, extras)
        }
        return builder.build()
    }

    /**
     * Call from MainActivity.onCreate on every launch.
     * Gathers/updates UMP consent first and initializes Mobile Ads once permitted.
     */
    fun initializeAndGatherConsent(activity: Activity) {
        val ctx = activity.applicationContext
        appContext = ctx
        Log.i(
            TAG,
            "AdMob startup: testMode=${AdConfig.isTestMode}, officialTestAppId=${AdConfig.isUsingOfficialTestAppId}, validAppId=${AdConfig.isValidAppId(AdConfig.appId)}, validInterstitialUnit=${AdConfig.isValidAdUnitId(AdConfig.interstitialAdUnitId)}, validRewardedUnit=${AdConfig.isValidAdUnitId(AdConfig.rewardedAdUnitId)}."
        )
        ConsentManager.gatherConsent(activity) { canRequestAds ->
            if (canRequestAds) {
                initializeMobileAdsOnce(ctx)
            } else {
                Log.w(TAG, "AdMob SDK initialization deferred: consent requirements not yet satisfied.")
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
        } else {
            Log.i(TAG, "Consent updated: ad requests remain disabled.")
        }
    }

    private fun initializeMobileAdsOnce(context: Context) {
        runOnMain {
            if (!isSdkInitStarted.compareAndSet(false, true)) {
                if (isSdkReady.get()) {
                    preloadInterstitial(context)
                    preloadRewarded(context)
                } else {
                    Log.d(TAG, "AdMob SDK initialization already in progress.")
                }
                return@runOnMain
            }

            if (!AdConfig.isValidAppId(AdConfig.appId)) {
                isSdkInitStarted.set(false)
                Log.e(TAG, "AdMob SDK initialization aborted: App ID format is invalid (expected ca-app-pub-...~...).")
                return@runOnMain
            }

            Log.i(
                TAG,
                "AdMob SDK initialization started (testMode=${AdConfig.isTestMode}, npa=${ConsentManager.useNonPersonalizedAds.value})."
            )
            try {
                if (AdConfig.isTestMode) {
                    val requestConfig = RequestConfiguration.Builder()
                        .setTestDeviceIds(listOf(AdRequest.DEVICE_ID_EMULATOR))
                        .build()
                    MobileAds.setRequestConfiguration(requestConfig)
                }
                MobileAds.initialize(context) { initStatus ->
                    runOnMain {
                        isSdkReady.set(true)
                        _isSdkInitialized.value = true
                        val adapterSummary = initStatus.adapterStatusMap.entries.joinToString(", ") { (name, status) ->
                            "${name.substringAfterLast('.')}:${status.initializationState}"
                        }
                        Log.i(
                            TAG,
                            "AdMob SDK initialization completed (testMode=${AdConfig.isTestMode}, adapters=[$adapterSummary])."
                        )
                        preloadInterstitial(context)
                        preloadRewarded(context)
                    }
                }
            } catch (e: Exception) {
                isSdkInitStarted.set(false)
                isSdkReady.set(false)
                _isSdkInitialized.value = false
                Log.e(TAG, "AdMob SDK initialization failed: ${e.message}", e)
            }
        }
    }

    fun preloadInterstitial(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: appContext ?: return
        appContext = ctx

        if (!ConsentManager.canRequestAds.value) {
            Log.d(TAG, "Interstitial preload skipped: consent not yet satisfied.")
            return
        }
        if (!isSdkReady.get()) {
            Log.d(TAG, "Interstitial preload deferred: SDK not initialized yet; ensuring initialization.")
            initializeMobileAdsOnce(ctx)
            return
        }

        val unitId = AdConfig.interstitialAdUnitId
        if (!AdConfig.isValidAdUnitId(unitId)) {
            val msg = "Invalid Interstitial Ad Unit ID format."
            Log.e(TAG, msg)
            _interstitialState.value = AdLoadState.Failed(msg)
            return
        }

        if (loadedInterstitial != null) {
            Log.d(TAG, "Interstitial preload skipped: ad already loaded and ready.")
            return
        }
        if (!isInterstitialLoading.compareAndSet(false, true)) {
            Log.d(TAG, "Interstitial preload skipped: load already in progress.")
            return
        }

        runOnMain {
            _interstitialState.value = AdLoadState.Loading
            Log.i(
                TAG,
                "Interstitial ad request started (testMode=${AdConfig.isTestMode}, npa=${ConsentManager.useNonPersonalizedAds.value})."
            )
            try {
                InterstitialAd.load(
                    ctx,
                    unitId,
                    buildAdRequest(),
                    object : InterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: InterstitialAd) {
                            isInterstitialLoading.set(false)
                            interstitialRetryAttempt = 0
                            cancelInterstitialRetry()
                            loadedInterstitial = ad
                            _interstitialState.value = AdLoadState.Ready
                            Log.i(TAG, "Interstitial ad loaded successfully.")
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            isInterstitialLoading.set(false)
                            loadedInterstitial = null
                            _interstitialState.value = AdLoadState.Failed(
                                message = friendlyAdLoadMessage(error.code, error.message),
                                errorCode = error.code
                            )
                            if (isTransientNoFillOrNetwork(error.code)) {
                                Log.w(
                                    TAG,
                                    "Interstitial ad currently unavailable (code=${error.code}, domain=${error.domain}): ${error.message}"
                                )
                                scheduleInterstitialRetry(ctx)
                            } else {
                                Log.e(
                                    TAG,
                                    "Interstitial ad failed to load (code=${error.code}, domain=${error.domain}): ${error.message}"
                                )
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                isInterstitialLoading.set(false)
                loadedInterstitial = null
                _interstitialState.value = AdLoadState.Failed(e.message ?: "Load failed")
                Log.e(TAG, "Interstitial ad load threw exception: ${e.message}", e)
            }
        }
    }

    fun preloadRewarded(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: appContext ?: return
        appContext = ctx

        if (!ConsentManager.canRequestAds.value) {
            Log.d(TAG, "Rewarded preload skipped: consent not yet satisfied.")
            return
        }
        if (!isSdkReady.get()) {
            Log.d(TAG, "Rewarded preload deferred: SDK not initialized yet; ensuring initialization.")
            initializeMobileAdsOnce(ctx)
            return
        }

        val unitId = AdConfig.rewardedAdUnitId
        if (!AdConfig.isValidAdUnitId(unitId)) {
            val msg = "Invalid Rewarded Ad Unit ID format."
            Log.e(TAG, msg)
            pendingShowRewarded.set(false)
            pendingRewardedActivityRef = null
            _rewardedState.value = AdLoadState.Failed(msg)
            return
        }

        if (loadedRewarded != null) {
            Log.d(TAG, "Rewarded preload skipped: ad already loaded and ready.")
            if (pendingShowRewarded.getAndSet(false)) {
                val pendingActivity = pendingRewardedActivityRef?.get()
                pendingRewardedActivityRef = null
                if (pendingActivity != null) {
                    presentLoadedRewarded(pendingActivity, loadedRewarded)
                }
            }
            return
        }
        if (!isRewardedLoading.compareAndSet(false, true)) {
            Log.d(TAG, "Rewarded preload skipped: load already in progress.")
            return
        }

        runOnMain {
            _rewardedState.value = AdLoadState.Loading
            Log.i(
                TAG,
                "Rewarded ad request started (testMode=${AdConfig.isTestMode}, npa=${ConsentManager.useNonPersonalizedAds.value})."
            )
            try {
                RewardedAd.load(
                    ctx,
                    unitId,
                    buildAdRequest(),
                    object : RewardedAdLoadCallback() {
                        override fun onAdLoaded(ad: RewardedAd) {
                            isRewardedLoading.set(false)
                            rewardedRetryAttempt = 0
                            cancelRewardedRetry()
                            loadedRewarded = ad
                            _rewardedState.value = AdLoadState.Ready
                            Log.i(TAG, "Rewarded ad loaded successfully.")
                            if (pendingShowRewarded.getAndSet(false)) {
                                val pendingActivity = pendingRewardedActivityRef?.get()
                                pendingRewardedActivityRef = null
                                if (pendingActivity != null && !pendingActivity.isFinishing && !pendingActivity.isDestroyed) {
                                    presentLoadedRewarded(pendingActivity, ad)
                                } else {
                                    Log.d(TAG, "Pending rewarded ad auto-show canceled: activity no longer active.")
                                }
                            }
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            isRewardedLoading.set(false)
                            loadedRewarded = null
                            val wasPendingShow = pendingShowRewarded.getAndSet(false)
                            pendingRewardedActivityRef = null
                            val friendlyMessage = friendlyAdLoadMessage(error.code, error.message)
                            _rewardedState.value = AdLoadState.Failed(
                                message = friendlyMessage,
                                errorCode = error.code
                            )
                            if (isTransientNoFillOrNetwork(error.code)) {
                                Log.w(
                                    TAG,
                                    "Rewarded ad currently unavailable (code=${error.code}, domain=${error.domain}): ${error.message}"
                                )
                                scheduleRewardedRetry(ctx)
                            } else {
                                Log.e(
                                    TAG,
                                    "Rewarded ad failed to load (code=${error.code}, domain=${error.domain}): ${error.message}"
                                )
                            }
                            if (wasPendingShow) {
                                _lastRewardFeedback.value = RewardUiFeedback.Unavailable(friendlyMessage)
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                isRewardedLoading.set(false)
                loadedRewarded = null
                val wasPendingShow = pendingShowRewarded.getAndSet(false)
                pendingRewardedActivityRef = null
                _rewardedState.value = AdLoadState.Failed(e.message ?: "Load failed")
                Log.e(TAG, "Rewarded ad load threw exception: ${e.message}", e)
                if (wasPendingShow) {
                    _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                        "Video ad could not be loaded: ${e.message ?: "Unknown error"}"
                    )
                }
            }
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
            Log.d(TAG, "Interstitial skipped: Activity unavailable.")
            safeProceed()
            return
        }

        if (!ConsentManager.canRequestAds.value) {
            Log.d(TAG, "Interstitial skipped: consent requirements not yet satisfied.")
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
            Log.d(
                TAG,
                "Interstitial skipped by policy/state (showing=${_isAdCurrentlyShowing.value}, callActive=$isCallActive, importantFlow=$isImportantFlowActive, sessionShown=${frequencyTracker.sessionShownCount()}/${AdConfig.interstitialPolicy.maxPerSession})."
            )
            preloadInterstitial(activity.applicationContext)
            safeProceed()
            return
        }

        val ad = loadedInterstitial
        if (ad == null) {
            Log.d(TAG, "Interstitial skipped: no ad loaded yet (state=${_interstitialState.value}); triggering preload for next chat open.")
            preloadInterstitial(activity.applicationContext)
            safeProceed()
            return
        }

        runOnMain {
            loadedInterstitial = null
            _interstitialState.value = AdLoadState.Idle
            _isAdCurrentlyShowing.value = true

            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    frequencyTracker.markShown(System.currentTimeMillis())
                    Log.i(TAG, "Interstitial ad displayed (sessionCount=${frequencyTracker.sessionShownCount()}).")
                }

                override fun onAdDismissedFullScreenContent() {
                    Log.i(TAG, "Interstitial ad dismissed.")
                    _isAdCurrentlyShowing.value = false
                    preloadInterstitial(activity.applicationContext)
                    safeProceed()
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "Interstitial ad failed to show (code=${adError.code}): ${adError.message}")
                    _isAdCurrentlyShowing.value = false
                    preloadInterstitial(activity.applicationContext)
                    safeProceed()
                }
            }

            try {
                ad.show(activity)
            } catch (e: Exception) {
                Log.e(TAG, "Interstitial show exception: ${e.message}", e)
                _isAdCurrentlyShowing.value = false
                preloadInterstitial(activity.applicationContext)
                safeProceed()
            }
        }
    }

    /**
     * Shows a Rewarded Video Ad strictly upon explicit user tap.
     * If no ad is loaded yet, loads it on demand and automatically shows it once ready
     * (unless the user leaves Bcoin Center first).
     * Grants reward ONLY inside Google's `OnUserEarnedRewardListener` callback, deduplicated per session.
     * While in Test Mode, rewards are recorded strictly in-memory and NEVER modify real Firestore Bcoin balances.
     */
    fun showRewardedAd(activity: Activity?) {
        if (_isAdCurrentlyShowing.value) {
            Log.d(TAG, "Rewarded ad request ignored: another full-screen ad is already showing.")
            return
        }
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable("Screen is unavailable. Please try again.")
            return
        }
        appContext = activity.applicationContext

        if (!ConsentManager.canRequestAds.value) {
            Log.w(TAG, "Rewarded ad blocked: privacy consent not satisfied (${ConsentManager.lastConsentError.value ?: "pending"}). Re-checking consent.")
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                "Privacy consent is still pending. Please check Settings -> Ad Privacy Options."
            )
            ConsentManager.gatherConsent(activity) { allowed ->
                if (allowed) {
                    initializeMobileAdsOnce(activity.applicationContext)
                }
            }
            return
        }

        val ad = loadedRewarded
        if (ad == null) {
            Log.i(TAG, "Rewarded ad not ready yet on tap; queuing load-and-show.")
            pendingRewardedActivityRef = WeakReference(activity)
            pendingShowRewarded.set(true)
            _rewardedState.value = AdLoadState.Loading
            preloadRewarded(activity.applicationContext)
            return
        }

        presentLoadedRewarded(activity, ad)
    }

    private fun presentLoadedRewarded(activity: Activity, ad: RewardedAd?) {
        if (ad == null || activity.isFinishing || activity.isDestroyed || _isAdCurrentlyShowing.value) {
            return
        }

        val presentationToken = UUID.randomUUID().toString()
        val rewardEarned = AtomicBoolean(false)

        runOnMain {
            loadedRewarded = null
            _rewardedState.value = AdLoadState.Idle
            _isAdCurrentlyShowing.value = true

            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    Log.i(TAG, "Rewarded ad displayed.")
                }

                override fun onAdDismissedFullScreenContent() {
                    Log.i(TAG, "Rewarded ad dismissed (rewardEarned=${rewardEarned.get()}).")
                    _isAdCurrentlyShowing.value = false
                    if (!rewardEarned.get()) {
                        _lastRewardFeedback.value = RewardUiFeedback.DismissedIncomplete
                    }
                    preloadRewarded(activity.applicationContext)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "Rewarded ad failed to show (code=${adError.code}): ${adError.message}")
                    _isAdCurrentlyShowing.value = false
                    _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                        "Video ad could not be displayed (code ${adError.code}). No reward was granted."
                    )
                    preloadRewarded(activity.applicationContext)
                }
            }

            try {
                ad.show(activity) { rewardItem ->
                    rewardEarned.set(true)
                    val amount = rewardItem.amount.coerceAtLeast(1)
                    val type = rewardItem.type.ifBlank { AdConfig.DEFAULT_TEST_REWARD_TYPE }
                    Log.i(
                        TAG,
                        "Reward earned callback received (amount=$amount, type=$type, testMode=${AdConfig.isTestMode})."
                    )
                    handleEarnedRewardCallback(
                        sessionToken = presentationToken,
                        amount = amount,
                        type = type,
                        sourceLabel = "Google Rewarded Test Ad",
                        isSimulated = false
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Rewarded show exception: ${e.message}", e)
                _isAdCurrentlyShowing.value = false
                _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                    "Video ad could not be displayed. No reward was granted."
                )
                preloadRewarded(activity.applicationContext)
            }
        }
    }

    fun cancelPendingRewardedShow() {
        pendingShowRewarded.set(false)
        pendingRewardedActivityRef = null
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
        Log.i(TAG, "Simulated reward callback triggered (testDuplicate=$testDuplicate).")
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
            Log.w(TAG, "Duplicate reward callback ignored for token=${sessionToken.take(8)}.")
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
            Log.i(TAG, "Test Mode reward recorded locally (session=${event.sessionId}); real Firestore Bcoin balance unchanged.")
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
        Log.d(TAG, "Recorded call end timestamp for post-call interstitial gap protection.")
    }

    private fun isTransientNoFillOrNetwork(errorCode: Int): Boolean =
        errorCode == AdRequest.ERROR_CODE_NO_FILL || errorCode == AdRequest.ERROR_CODE_NETWORK_ERROR

    private fun friendlyAdLoadMessage(errorCode: Int, fallback: String?): String = when (errorCode) {
        AdRequest.ERROR_CODE_NO_FILL -> "No video ad is available right now. Please try again in a moment."
        AdRequest.ERROR_CODE_NETWORK_ERROR -> "Unable to load an ad right now. Please check your internet connection."
        else -> fallback?.takeIf { it.isNotBlank() } ?: "Ad unavailable right now. Please try again later."
    }

    private fun cancelInterstitialRetry() {
        interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        interstitialRetryRunnable = null
    }

    private fun cancelRewardedRetry() {
        rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        rewardedRetryRunnable = null
    }

    private fun scheduleInterstitialRetry(context: Context) {
        if (interstitialRetryAttempt >= MAX_RETRY_ATTEMPTS || interstitialRetryRunnable != null) return
        val delayMs = RETRY_DELAYS_MS[interstitialRetryAttempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
        interstitialRetryAttempt += 1
        val runnable = Runnable {
            interstitialRetryRunnable = null
            if (loadedInterstitial == null && !isInterstitialLoading.get()) {
                Log.d(TAG, "Retrying interstitial ad preload (attempt $interstitialRetryAttempt/$MAX_RETRY_ATTEMPTS).")
                preloadInterstitial(context)
            }
        }
        interstitialRetryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    private fun scheduleRewardedRetry(context: Context) {
        if (rewardedRetryAttempt >= MAX_RETRY_ATTEMPTS || rewardedRetryRunnable != null) return
        val delayMs = RETRY_DELAYS_MS[rewardedRetryAttempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
        rewardedRetryAttempt += 1
        val runnable = Runnable {
            rewardedRetryRunnable = null
            if (loadedRewarded == null && !isRewardedLoading.get()) {
                Log.d(TAG, "Retrying rewarded ad preload (attempt $rewardedRetryAttempt/$MAX_RETRY_ATTEMPTS).")
                preloadRewarded(context)
            }
        }
        rewardedRetryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
    }

    fun resetSessionState() {
        frequencyTracker.resetSession()
        rewardDeduplicator.reset()
        cancelPendingRewardedShow()
        cancelInterstitialRetry()
        cancelRewardedRetry()
        interstitialRetryAttempt = 0
        rewardedRetryAttempt = 0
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
