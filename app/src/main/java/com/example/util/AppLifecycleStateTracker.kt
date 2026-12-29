package com.example.util

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.lang.ref.WeakReference
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Pure policy engine for deciding whether a system tray notification should be posted
 * based on app foreground state and active in-app UI context.
 */
object ForegroundNotificationPolicy {

    private val CALL_TYPES = setOf("call", "voice_call", "video_call")

    fun shouldPostSystemNotification(
        isAppInForeground: Boolean,
        type: String,
        targetId: String = "",
        activeChatMatchId: String? = null,
        isOnCallScreen: Boolean = false,
        activeCallId: String? = null
    ): Boolean {
        val normType = type.trim().lowercase()
        if (normType == "call_cancel") return false

        if (normType in CALL_TYPES) {
            if (!isAppInForeground) return true
            if (isOnCallScreen) {
                if (activeCallId.isNullOrBlank() || targetId.isBlank() || activeCallId == targetId) {
                    return false
                }
            }
            // In foreground on normal screens, IncomingCallDialog presents the live call immediately;
            // suppress duplicate system tray call banner while active in Bondly.
            return false
        }

        // For all non-call notifications (chat, match_request, match_accepted, welcome,
        // admin_announcement, system), real-time Firestore UI listeners update the app
        // while foregrounded, so suppress duplicate Android tray notifications.
        return !isAppInForeground
    }

    /**
     * Returns true when a local OS tray alert must be suppressed because the notification
     * was already delivered/read or already dispatched by FCM (pushDispatched=true / queued).
     * Does NOT alter inbox visibility or read/unread state.
     */
    fun shouldSuppressTrayNotification(
        alreadyDisplayedOrDelivered: Boolean,
        pushDispatched: Boolean,
        deliveryStatus: String
    ): Boolean {
        if (alreadyDisplayedOrDelivered) return true
        val normStatus = deliveryStatus.trim().lowercase()
        return pushDispatched || normStatus == "queued"
    }
}

/**
 * Tracks real foreground/background process transitions using ActivityLifecycleCallbacks
 * plus active chat / call screen context without polling or always-on background services.
 */
object AppLifecycleStateTracker {

    private val registered = AtomicBoolean(false)
    private val startedActivities = AtomicInteger(0)
    private val hasEnteredForegroundOnce = AtomicBoolean(false)

    @Volatile
    private var currentActivityRef: WeakReference<Activity>? = null

    @Volatile
    var onInitialColdStartForeground: ((Activity?) -> Unit)? = null

    @Volatile
    var onAppEnteredBackground: (() -> Unit)? = null

    @Volatile
    var onAppReturnedToForeground: ((Activity?) -> Unit)? = null

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    private val _activeChatMatchId = MutableStateFlow<String?>(null)
    val activeChatMatchId: StateFlow<String?> = _activeChatMatchId.asStateFlow()

    private val _isOnCallScreen = MutableStateFlow(false)
    val isOnCallScreen: StateFlow<Boolean> = _isOnCallScreen.asStateFlow()

    private val _activeCallId = MutableStateFlow<String?>(null)
    val activeCallId: StateFlow<String?> = _activeCallId.asStateFlow()

    private val _isInAlertsScreen = MutableStateFlow(false)
    val isInAlertsScreen: StateFlow<Boolean> = _isInAlertsScreen.asStateFlow()

    val currentActivity: Activity?
        get() = currentActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }

    fun register(application: Application) {
        if (!registered.compareAndSet(false, true)) return
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
                currentActivityRef = WeakReference(activity)
            }

            override fun onActivityStarted(activity: Activity) {
                currentActivityRef = WeakReference(activity)
                val count = startedActivities.incrementAndGet()
                if (count > 0 && !_isAppInForeground.value) {
                    val isGenuineReturn = hasEnteredForegroundOnce.getAndSet(true)
                    _isAppInForeground.value = true
                    if (isGenuineReturn) {
                        onAppReturnedToForeground?.invoke(activity)
                    } else {
                        onInitialColdStartForeground?.invoke(activity)
                    }
                }
            }

            override fun onActivityResumed(activity: Activity) {
                currentActivityRef = WeakReference(activity)
                if (startedActivities.get() > 0 && !_isAppInForeground.value) {
                    val isGenuineReturn = hasEnteredForegroundOnce.getAndSet(true)
                    _isAppInForeground.value = true
                    if (isGenuineReturn) {
                        onAppReturnedToForeground?.invoke(activity)
                    } else {
                        onInitialColdStartForeground?.invoke(activity)
                    }
                }
            }

            override fun onActivityPaused(activity: Activity) = Unit

            override fun onActivityStopped(activity: Activity) {
                val remaining = startedActivities.decrementAndGet().coerceAtLeast(0)
                startedActivities.set(remaining)
                if (remaining == 0 && !activity.isChangingConfigurations) {
                    _isAppInForeground.value = false
                    onAppEnteredBackground?.invoke()
                }
            }

            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit

            override fun onActivityDestroyed(activity: Activity) {
                if (currentActivityRef?.get() === activity) {
                    currentActivityRef = null
                }
            }
        })
    }

    fun setActiveChat(matchId: String?) {
        _activeChatMatchId.value = matchId?.trim()?.takeIf { it.isNotEmpty() }
    }

    fun setCallScreenState(inCall: Boolean, callId: String? = null) {
        _isOnCallScreen.value = inCall
        _activeCallId.value = if (inCall) callId?.trim()?.takeIf { it.isNotEmpty() } else null
    }

    fun setInAlertsScreen(inAlerts: Boolean) {
        _isInAlertsScreen.value = inAlerts
    }

    fun currentAppStateString(): String = if (_isAppInForeground.value) "foreground" else "background"
}
