package com.example.ads

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.example.util.AppLifecycleStateTracker
import com.google.ads.mediation.admob.AdMobAdapter
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.RequestConfiguration
import com.google.android.gms.ads.appopen.AppOpenAd
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.rewarded.RewardedAd
import com.example.util.BcoinPolicy
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.lang.ref.WeakReference
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Reusable, lifecycle-safe Google Mobile Ads manager for Mini Match.
 *
 * Guarantees:
 * - Mobile Ads SDK is initialized strictly ONCE (with retry only if a prior init threw), on the main UI thread,
 *   and ONLY after UMP consent conditions are satisfied (or test-only non-personalized fallback for Google's sample App ID).
 * - Every `load` and `show` call executes strictly on Android's main UI thread.
 * - Dedicated App Open Ad format with 4-hour cache freshness and foreground cooldown.
 * - Never blocks app opening, chat entry, calls, login, or onboarding if ads fail or are unavailable.
 * - Never displays multiple full-screen ads simultaneously.
 * - Enforces global cooldown after ANY dismissed full-screen ad, plus 2 meaningful actions between Interstitials.
 * - Grants Rewarded Ad rewards strictly inside `onUserEarnedReward`, deduplicated per ad view.
 * - Production Rewarded Ad credits are NEVER written from the client without server-side verification (SSV).
 * - Comprehensive diagnostic logging without printing secret values.
 */
object BondlyAdManager {
    private const val TAG = "BondlyAdManager"

    private val mainHandler = Handler(Looper.getMainLooper())
    private val rewardScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val isSdkInitStarted = AtomicBoolean(false)

    /**
     * Hook wired by the signed-in session (BondlyApp / BcoinCenterScreen) to persist
     * deduplicated rewarded-ad Bcoin credits atomically in Firestore strictly after
     * Google AdMob invokes `OnUserEarnedRewardListener`.
     */
    @Volatile
    var onRewardVerifiedForCredit: (suspend (sessionToken: String, isTestMode: Boolean) -> Result<Long>)? = null
    private val isSdkReady = AtomicBoolean(false)
    private val isAppOpenLoading = AtomicBoolean(false)
    private val isInterstitialLoading = AtomicBoolean(false)
    private val isRewardedLoading = AtomicBoolean(false)
    private val pendingShowRewarded = AtomicBoolean(false)

    private const val MAX_RETRY_ATTEMPTS = 3
    private val RETRY_DELAYS_MS = longArrayOf(30_000L, 60_000L, 120_000L)

    private val appOpenTracker = AppOpenFrequencyTracker()
    private val coldStartCoordinator = ColdStartAppOpenCoordinator()
    private val frequencyTracker = InterstitialFrequencyTracker()
    private val rewardDeduplicator = RewardCallbackDeduplicator()
    private val lifecycleHooksRegistered = AtomicBoolean(false)

    @Volatile
    private var appOpenRetryAttempt = 0
    @Volatile
    private var interstitialRetryAttempt = 0
    @Volatile
    private var rewardedRetryAttempt = 0
    private var appOpenRetryRunnable: Runnable? = null
    private var interstitialRetryRunnable: Runnable? = null
    private var rewardedRetryRunnable: Runnable? = null
    private var coldStartExpiryRunnable: Runnable? = null

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var coldStartActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var pendingRewardedActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var runtimeIsCallActive: Boolean = false

    @Volatile
    private var runtimeIsImportantFlowActive: Boolean = false

    @Volatile
    private var loadedAppOpen: AppOpenAd? = null
    @Volatile
    private var appOpenLoadTimeMs: Long = 0L

    @Volatile
    private var loadedInterstitial: InterstitialAd? = null

    @Volatile
    private var loadedRewarded: RewardedAd? = null

    private val _isSdkInitialized = MutableStateFlow(false)
    val isSdkInitialized: StateFlow<Boolean> = _isSdkInitialized.asStateFlow()

    private val _isAdCurrentlyShowing = MutableStateFlow(false)
    val isAdCurrentlyShowing: StateFlow<Boolean> = _isAdCurrentlyShowing.asStateFlow()

    private val _appOpenState = MutableStateFlow<AdLoadState>(AdLoadState.Idle)
    val appOpenState: StateFlow<AdLoadState> = _appOpenState.asStateFlow()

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

    private fun recordAnyFullScreenAdDismissed(nowMs: Long = System.currentTimeMillis()) {
        appOpenTracker.recordAnyFullScreenAdDismissed(nowMs)
        frequencyTracker.recordAnyFullScreenAdDismissed(nowMs)
    }

    /**
     * Registers process-level foreground/background hooks once in BondlyApplication.onCreate().
     * Distinguishes true background/lock-screen returns from initial cold starts so App Open Ads
     * are evaluated reliably on BOTH cold launch and returning to the app.
     */
    fun registerLifecycleHooks(context: Context) {
        appContext = context.applicationContext
        if (!lifecycleHooksRegistered.compareAndSet(false, true)) return

        AppLifecycleStateTracker.onInitialColdStartForeground = { activity ->
            tryShowPendingColdStartAppOpen(activity ?: coldStartActivityRef?.get())
        }

        AppLifecycleStateTracker.onAppEnteredBackground = {
            cancelColdStartWindow()
            recordAppBackgrounded()
            Log.d(TAG, "App moved to background; recorded timestamp for App Open return cooldown.")
        }

        AppLifecycleStateTracker.onAppReturnedToForeground = { activity ->
            val targetActivity = activity ?: AppLifecycleStateTracker.currentActivity
            val callActive = runtimeIsCallActive || AppLifecycleStateTracker.isOnCallScreen.value
            val importantFlow = runtimeIsImportantFlowActive || ConsentManager.isConsentFormShowing.value
            showAppOpenAdIfEligible(
                activity = targetActivity,
                isCallActive = callActive,
                isImportantFlowActive = importantFlow,
                isForegroundReturn = true
            )
        }
    }

    /**
     * Updates live UI context guards (active/incoming calls, active chat, onboarding, consent form)
     * so App Open Ads never interrupt sensitive screens or overlap calls.
     */
    fun setRuntimeAdContext(
        isCallActive: Boolean,
        isImportantFlowActive: Boolean
    ) {
        runtimeIsCallActive = isCallActive
        runtimeIsImportantFlowActive = isImportantFlowActive
        if (isCallActive) {
            cancelColdStartWindow()
        } else if (!isImportantFlowActive && loadedAppOpen != null) {
            tryShowPendingColdStartAppOpen(AppLifecycleStateTracker.currentActivity ?: coldStartActivityRef?.get())
        }
    }

    /**
     * Call from MainActivity.onCreate on initial cold launch (savedInstanceState == null).
     * Opens a bounded non-blocking cold-start window so an App Open Ad that finishes loading
     * during startup displays ONCE without freezing the splash screen or popping up late.
     */
    fun onColdStartLaunch(
        activity: Activity,
        isSuppressedLaunch: Boolean
    ) {
        val ctx = activity.applicationContext
        appContext = ctx
        coldStartActivityRef = WeakReference(activity)
        val nowMs = System.currentTimeMillis()
        coldStartCoordinator.beginLaunch(launchTimeMs = nowMs, isSuppressed = isSuppressedLaunch)

        if (!isSuppressedLaunch && coldStartCoordinator.isWindowActive(nowMs)) {
            scheduleColdStartWindowExpiry(coldStartCoordinator.remainingWindowMs(nowMs))
            Log.i(
                TAG,
                "Cold-start App Open window opened (${AdConfig.appOpenPolicy.coldStartWaitWindowMs}ms max wait)."
            )
        } else if (isSuppressedLaunch) {
            Log.i(TAG, "Cold-start App Open suppressed (launched from notification/call intent).")
        }

        initializeAndGatherConsent(activity)
        tryShowPendingColdStartAppOpen(activity)
    }

    /**
     * Call from MainActivity.onCreate on every launch.
     * Gathers/updates UMP consent first and initializes Mobile Ads immediately if cached consent
     * already allows requests (or once consent gathering finishes).
     */
    fun initializeAndGatherConsent(activity: Activity) {
        val ctx = activity.applicationContext
        appContext = ctx
        Log.i(
            TAG,
            "AdMob startup: testMode=${AdConfig.isTestMode}, officialTestAppId=${AdConfig.isUsingOfficialTestAppId}, validAppId=${AdConfig.isValidAppId(AdConfig.appId)}, validAppOpenUnit=${AdConfig.isValidAdUnitId(AdConfig.appOpenAdUnitId)}, validInterstitialUnit=${AdConfig.isValidAdUnitId(AdConfig.interstitialAdUnitId)}, validRewardedUnit=${AdConfig.isValidAdUnitId(AdConfig.rewardedAdUnitId)}."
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
                    preloadAppOpenAd(context)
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
                        preloadAppOpenAd(context)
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

    /**
     * Preloads a dedicated Google App Open Ad and records load time for 4-hour expiry enforcement.
     */
    fun preloadAppOpenAd(context: Context? = appContext) {
        val ctx = context?.applicationContext ?: appContext ?: return
        appContext = ctx

        if (!ConsentManager.canRequestAds.value) {
            Log.d(TAG, "App Open preload skipped: consent not yet satisfied.")
            return
        }
        if (!isSdkReady.get()) {
            Log.d(TAG, "App Open preload deferred: SDK not initialized yet; ensuring initialization.")
            initializeMobileAdsOnce(ctx)
            return
        }

        val unitId = AdConfig.appOpenAdUnitId
        if (!AdConfig.isValidAdUnitId(unitId)) {
            val msg = "Invalid App Open Ad Unit ID format."
            Log.e(TAG, msg)
            _appOpenState.value = AdLoadState.Failed(msg)
            return
        }

        val nowMs = System.currentTimeMillis()
        if (loadedAppOpen != null) {
            if (appOpenTracker.isCacheFresh(appOpenLoadTimeMs, nowMs)) {
                Log.d(TAG, "App Open preload skipped: fresh ad already loaded and ready.")
                return
            } else {
                Log.i(TAG, "App Open cached ad expired (>4h); discarding and reloading.")
                loadedAppOpen = null
                appOpenLoadTimeMs = 0L
                _appOpenState.value = AdLoadState.Idle
            }
        }
        if (!isAppOpenLoading.compareAndSet(false, true)) {
            Log.d(TAG, "App Open preload skipped: load already in progress.")
            return
        }

        runOnMain {
            _appOpenState.value = AdLoadState.Loading
            Log.i(
                TAG,
                "App Open ad request started (testMode=${AdConfig.isTestMode}, npa=${ConsentManager.useNonPersonalizedAds.value})."
            )
            try {
                AppOpenAd.load(
                    ctx,
                    unitId,
                    buildAdRequest(),
                    object : AppOpenAd.AppOpenAdLoadCallback() {
                        override fun onAdLoaded(ad: AppOpenAd) {
                            isAppOpenLoading.set(false)
                            appOpenRetryAttempt = 0
                            cancelAppOpenRetry()
                            loadedAppOpen = ad
                            appOpenLoadTimeMs = System.currentTimeMillis()
                            _appOpenState.value = AdLoadState.Ready
                            Log.i(TAG, "App Open ad loaded successfully.")
                            tryShowPendingColdStartAppOpen(
                                AppLifecycleStateTracker.currentActivity ?: coldStartActivityRef?.get()
                            )
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            isAppOpenLoading.set(false)
                            loadedAppOpen = null
                            appOpenLoadTimeMs = 0L
                            // Close cold-start window on load failure so a later retry never pops up unexpectedly mid-app.
                            cancelColdStartWindow()
                            _appOpenState.value = AdLoadState.Failed(
                                message = friendlyAdLoadMessage(error.code, error.message),
                                errorCode = error.code
                            )
                            if (isTransientNoFillOrNetwork(error.code)) {
                                Log.w(
                                    TAG,
                                    "App Open ad currently unavailable (code=${error.code}, domain=${error.domain}): ${error.message}"
                                )
                                scheduleAppOpenRetry(ctx)
                            } else {
                                Log.e(
                                    TAG,
                                    "App Open ad failed to load (code=${error.code}, domain=${error.domain}): ${error.message}"
                                )
                            }
                        }
                    }
                )
            } catch (e: Exception) {
                isAppOpenLoading.set(false)
                loadedAppOpen = null
                appOpenLoadTimeMs = 0L
                _appOpenState.value = AdLoadState.Failed(e.message ?: "Load failed")
                Log.e(TAG, "App Open ad load threw exception: ${e.message}", e)
            }
        }
    }

    /**
     * Attempts to show a fresh preloaded App Open Ad at splash completion or foreground return.
     * NEVER blocks app startup or foreground resume if unavailable, expired, capped, or cooling down.
     * Guarantees `onProceed` runs strictly once.
     */
    fun showAppOpenAdIfEligible(
        activity: Activity?,
        isCallActive: Boolean,
        isImportantFlowActive: Boolean,
        isForegroundReturn: Boolean,
        onProceed: () -> Unit = {}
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
        if (!ConsentManager.canRequestAds.value || ConsentManager.isConsentFormShowing.value) {
            safeProceed()
            return
        }

        val nowMs = System.currentTimeMillis()
        val ad = loadedAppOpen
        if (ad == null || !appOpenTracker.isCacheFresh(appOpenLoadTimeMs, nowMs)) {
            if (ad != null) {
                loadedAppOpen = null
                appOpenLoadTimeMs = 0L
                _appOpenState.value = AdLoadState.Idle
            }
            preloadAppOpenAd(activity.applicationContext)
            safeProceed()
            return
        }

        if (!appOpenTracker.canShow(
                nowMs = nowMs,
                loadTimeMs = appOpenLoadTimeMs,
                isAdShowing = _isAdCurrentlyShowing.value,
                isCallActive = isCallActive,
                isImportantFlowActive = isImportantFlowActive,
                isForegroundReturn = isForegroundReturn
            )
        ) {
            Log.d(
                TAG,
                "App Open ad skipped by policy/state (showing=${_isAdCurrentlyShowing.value}, callActive=$isCallActive, importantFlow=$isImportantFlowActive, return=$isForegroundReturn, sessionShown=${appOpenTracker.sessionShownCount()}/${AdConfig.appOpenPolicy.maxPerSession})."
            )
            safeProceed()
            return
        }

        // Prevent duplicate cold-start attempts for the same launch
        if (!isForegroundReturn && coldStartCoordinator.isConsumed()) {
            safeProceed()
            return
        }

        runOnMain {
            if (!isForegroundReturn) {
                coldStartCoordinator.markConsumed()
                cancelColdStartWindowExpiry()
            }
            loadedAppOpen = null
            appOpenLoadTimeMs = 0L
            _appOpenState.value = AdLoadState.Idle
            _isAdCurrentlyShowing.value = true

            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    appOpenTracker.markShown(System.currentTimeMillis())
                    Log.i(TAG, "App Open ad displayed (coldStart=${!isForegroundReturn}, sessionCount=${appOpenTracker.sessionShownCount()}).")
                }

                override fun onAdDismissedFullScreenContent() {
                    Log.i(TAG, "App Open ad dismissed.")
                    _isAdCurrentlyShowing.value = false
                    recordAnyFullScreenAdDismissed()
                    preloadAppOpenAd(activity.applicationContext)
                    safeProceed()
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "App Open ad failed to show (code=${adError.code}): ${adError.message}")
                    _isAdCurrentlyShowing.value = false
                    preloadAppOpenAd(activity.applicationContext)
                    safeProceed()
                }
            }

            try {
                ad.show(activity)
            } catch (e: Exception) {
                Log.e(TAG, "App Open show exception: ${e.message}", e)
                _isAdCurrentlyShowing.value = false
                preloadAppOpenAd(activity.applicationContext)
                safeProceed()
            }
        }
    }

    fun recordAppBackgrounded() {
        appOpenTracker.recordBackgrounded(System.currentTimeMillis())
    }

    fun recordMeaningfulAction() {
        frequencyTracker.recordMeaningfulAction()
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
                        "Unable to load a video ad right now. Please try again shortly."
                    )
                }
            }
        }
    }

    /**
     * Attempts to show a preloaded Interstitial Ad when the user manually opens a conversation.
     * NEVER blocks chat entry: if unavailable, capped, cooling down, under 2 meaningful actions, or failed,
     * `onProceed` runs immediately. Guarantees `onProceed` runs strictly once.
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
                "Interstitial skipped by policy/state (showing=${_isAdCurrentlyShowing.value}, callActive=$isCallActive, importantFlow=$isImportantFlowActive, actions=${frequencyTracker.actionsSinceLastAd()}/${AdConfig.interstitialPolicy.minActionsBetweenAds}, sessionShown=${frequencyTracker.sessionShownCount()}/${AdConfig.interstitialPolicy.maxPerSession})."
            )
            preloadInterstitial(activity.applicationContext)
            safeProceed()
            return
        }

        val ad = loadedInterstitial
        if (ad == null) {
            Log.d(TAG, "Interstitial skipped: no ad loaded yet (state=${_interstitialState.value}); triggering preload for next transition.")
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
                    recordAnyFullScreenAdDismissed()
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
     * Production credits require AdMob Server-Side Verification (SSV) and are NEVER written blindly by the client.
     */
    fun showRewardedAd(activity: Activity?) {
        if (_isAdCurrentlyShowing.value) {
            Log.d(TAG, "Rewarded ad request ignored: another full-screen ad is already showing.")
            return
        }
        if (activity == null || activity.isFinishing || activity.isDestroyed) {
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable("Unable to open the ad right now. Please try again.")
            return
        }
        appContext = activity.applicationContext

        if (!ConsentManager.canRequestAds.value) {
            Log.w(TAG, "Rewarded ad deferred: privacy consent not satisfied (${ConsentManager.lastConsentError.value ?: "pending"}). Re-checking consent.")
            val message = if (ConsentManager.isPrivacyOptionsRequired.value) {
                "Please review your Ad Privacy Options in Settings before watching an ad."
            } else {
                "Ads are not ready yet. Please try again in a moment."
            }
            _lastRewardFeedback.value = RewardUiFeedback.Unavailable(message)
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
                    recordAnyFullScreenAdDismissed()
                    if (!rewardEarned.get()) {
                        _lastRewardFeedback.value = RewardUiFeedback.DismissedIncomplete
                    }
                    preloadRewarded(activity.applicationContext)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "Rewarded ad failed to show (code=${adError.code}): ${adError.message}")
                    _isAdCurrentlyShowing.value = false
                    _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                        "Unable to display the video ad right now. No reward was earned."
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
                        sourceLabel = "Google Rewarded Ad",
                        isSimulated = false
                    )
                }
            } catch (e: Exception) {
                Log.e(TAG, "Rewarded show exception: ${e.message}", e)
                _isAdCurrentlyShowing.value = false
                _lastRewardFeedback.value = RewardUiFeedback.Unavailable(
                    "Unable to display the video ad right now. Please try again."
                )
                preloadRewarded(activity.applicationContext)
            }
        }
    }

    fun cancelPendingRewardedShow() {
        pendingShowRewarded.set(false)
        pendingRewardedActivityRef = null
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

        val isTest = AdConfig.isTestMode
        val rewardAmount = BcoinPolicy.activeConfig.rewardedAdAmount.coerceAtLeast(1L)
        if (isTest) {
            val event = TestRewardEvent(
                sessionId = sessionToken.take(8),
                rewardAmount = rewardAmount.toInt(),
                rewardType = type,
                sourceLabel = sourceLabel,
                timestampMs = System.currentTimeMillis()
            )
            _testRewardEvents.value = (listOf(event) + _testRewardEvents.value).take(10)
        }

        val creditHandler = onRewardVerifiedForCredit
        if (creditHandler == null) {
            _lastRewardFeedback.value = if (isTest) {
                RewardUiFeedback.EarnedTestMode(
                    amount = amount,
                    rewardType = type,
                    isSimulated = isSimulated
                )
            } else {
                RewardUiFeedback.EarnedPendingVerification(
                    amount = amount,
                    rewardType = type
                )
            }
            Log.w(TAG, "Reward callback received (testMode=$isTest), but no wallet credit handler is attached.")
            return
        }

        _lastRewardFeedback.value = RewardUiFeedback.Crediting(rewardAmount)
        rewardScope.launch {
            val result = creditHandler(sessionToken, isTest)
            result.onSuccess { newBalance ->
                _lastRewardFeedback.value = RewardUiFeedback.Credited(
                    amount = rewardAmount,
                    newBalance = newBalance,
                    isTestMode = isTest
                )
                Log.i(TAG, "Rewarded ad credited +$rewardAmount Bcoin (testMode=$isTest, newBalance=$newBalance).")
            }.onFailure { err ->
                val message = when {
                    err is com.example.util.NoInternetException ->
                        "No internet connection. Your reward could not be saved yet."
                    err is com.google.firebase.firestore.FirebaseFirestoreException &&
                        err.code == com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED ->
                        "Could not add Bcoin right now (please wait a few seconds or update app rules)."
                    else ->
                        "Your reward could not be credited right now. Please try again in a moment."
                }
                _lastRewardFeedback.value = RewardUiFeedback.Unavailable(message)
                Log.w(TAG, "Rewarded ad wallet credit failed (testMode=$isTest): ${err.message}")
            }
        }
    }

    fun clearRewardFeedback() {
        _lastRewardFeedback.value = null
    }

    fun recordCallEnded() {
        val nowMs = System.currentTimeMillis()
        frequencyTracker.recordCallEnded(nowMs)
        appOpenTracker.recordCallEnded(nowMs)
        Log.d(TAG, "Recorded call end timestamp for post-call ad gap protection.")
    }

    private fun isTransientNoFillOrNetwork(errorCode: Int): Boolean =
        errorCode == AdRequest.ERROR_CODE_NO_FILL || errorCode == AdRequest.ERROR_CODE_NETWORK_ERROR

    private fun friendlyAdLoadMessage(errorCode: Int, fallback: String?): String = when (errorCode) {
        AdRequest.ERROR_CODE_NO_FILL -> "No video ad is available right now. Please try again in a moment."
        AdRequest.ERROR_CODE_NETWORK_ERROR -> "Unable to load an ad right now. Please check your internet connection."
        else -> fallback?.takeIf { it.isNotBlank() } ?: "Ad unavailable right now. Please try again later."
    }

    private fun cancelAppOpenRetry() {
        appOpenRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        appOpenRetryRunnable = null
    }

    private fun cancelInterstitialRetry() {
        interstitialRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        interstitialRetryRunnable = null
    }

    private fun cancelRewardedRetry() {
        rewardedRetryRunnable?.let { mainHandler.removeCallbacks(it) }
        rewardedRetryRunnable = null
    }

    private fun scheduleAppOpenRetry(context: Context) {
        if (appOpenRetryAttempt >= MAX_RETRY_ATTEMPTS || appOpenRetryRunnable != null) return
        val delayMs = RETRY_DELAYS_MS[appOpenRetryAttempt.coerceAtMost(RETRY_DELAYS_MS.lastIndex)]
        appOpenRetryAttempt += 1
        val runnable = Runnable {
            appOpenRetryRunnable = null
            if (loadedAppOpen == null && !isAppOpenLoading.get()) {
                Log.d(TAG, "Retrying App Open ad preload (attempt $appOpenRetryAttempt/$MAX_RETRY_ATTEMPTS).")
                preloadAppOpenAd(context)
            }
        }
        appOpenRetryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs)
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

    private fun tryShowPendingColdStartAppOpen(activity: Activity?) {
        val nowMs = System.currentTimeMillis()
        if (!coldStartCoordinator.isWindowActive(nowMs)) return
        val targetActivity = activity?.takeIf { !it.isFinishing && !it.isDestroyed }
            ?: AppLifecycleStateTracker.currentActivity
            ?: return
        val ad = loadedAppOpen ?: return
        if (!appOpenTracker.isCacheFresh(appOpenLoadTimeMs, nowMs)) {
            loadedAppOpen = null
            appOpenLoadTimeMs = 0L
            _appOpenState.value = AdLoadState.Idle
            return
        }
        val isCallActive = runtimeIsCallActive || AppLifecycleStateTracker.isOnCallScreen.value
        val isImportantFlow = runtimeIsImportantFlowActive || ConsentManager.isConsentFormShowing.value
        val isEligible = ConsentManager.canRequestAds.value &&
            AppLifecycleStateTracker.isAppInForeground.value &&
            appOpenTracker.canShow(
                nowMs = nowMs,
                loadTimeMs = appOpenLoadTimeMs,
                isAdShowing = _isAdCurrentlyShowing.value,
                isCallActive = isCallActive,
                isImportantFlowActive = isImportantFlow,
                isForegroundReturn = false
            )
        if (!coldStartCoordinator.tryConsumeForShow(nowMs, isAdReady = true, isEligible = isEligible)) {
            return
        }
        cancelColdStartWindowExpiry()
        runOnMain {
            loadedAppOpen = null
            appOpenLoadTimeMs = 0L
            _appOpenState.value = AdLoadState.Idle
            _isAdCurrentlyShowing.value = true

            ad.fullScreenContentCallback = object : FullScreenContentCallback() {
                override fun onAdShowedFullScreenContent() {
                    appOpenTracker.markShown(System.currentTimeMillis())
                    Log.i(TAG, "App Open ad displayed on cold start (sessionCount=${appOpenTracker.sessionShownCount()}).")
                }

                override fun onAdDismissedFullScreenContent() {
                    Log.i(TAG, "Cold-start App Open ad dismissed.")
                    _isAdCurrentlyShowing.value = false
                    recordAnyFullScreenAdDismissed()
                    preloadAppOpenAd(targetActivity.applicationContext)
                }

                override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                    Log.e(TAG, "Cold-start App Open ad failed to show (code=${adError.code}): ${adError.message}")
                    _isAdCurrentlyShowing.value = false
                    preloadAppOpenAd(targetActivity.applicationContext)
                }
            }

            try {
                ad.show(targetActivity)
            } catch (e: Exception) {
                Log.e(TAG, "Cold-start App Open show exception: ${e.message}", e)
                _isAdCurrentlyShowing.value = false
                preloadAppOpenAd(targetActivity.applicationContext)
            }
        }
    }

    private fun scheduleColdStartWindowExpiry(delayMs: Long) {
        cancelColdStartWindowExpiry()
        val runnable = Runnable {
            coldStartExpiryRunnable = null
            if (!coldStartCoordinator.isConsumed()) {
                coldStartCoordinator.cancelWindow()
                Log.i(
                    TAG,
                    "Cold-start App Open window expired before ad became ready; keeping any later load cached for next foreground return."
                )
            }
        }
        coldStartExpiryRunnable = runnable
        mainHandler.postDelayed(runnable, delayMs.coerceAtLeast(0L))
    }

    private fun cancelColdStartWindowExpiry() {
        coldStartExpiryRunnable?.let { mainHandler.removeCallbacks(it) }
        coldStartExpiryRunnable = null
    }

    fun cancelColdStartWindow() {
        cancelColdStartWindowExpiry()
        coldStartCoordinator.cancelWindow()
    }

    fun resetSessionState() {
        appOpenTracker.resetSession()
        coldStartCoordinator.resetForNewLaunch()
        frequencyTracker.resetSession()
        rewardDeduplicator.reset()
        cancelColdStartWindowExpiry()
        cancelPendingRewardedShow()
        cancelAppOpenRetry()
        cancelInterstitialRetry()
        cancelRewardedRetry()
        appOpenRetryAttempt = 0
        interstitialRetryAttempt = 0
        rewardedRetryAttempt = 0
        runtimeIsCallActive = false
        runtimeIsImportantFlowActive = false
        _lastRewardFeedback.value = null
        onRewardVerifiedForCredit = null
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
