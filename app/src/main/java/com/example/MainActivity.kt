package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.ads.BondlyAdManager
import com.example.ui.BondlyApp
import com.example.ui.theme.BondlyTheme
import com.example.util.BondlyThemeMode
import com.example.util.NetworkConnectivityManager
import com.example.util.ThemePreferenceManager

data class NotificationPayload(
    val type: String = "",
    val targetId: String = "",
    val senderName: String = "",
    val callAction: String = "",
    val callType: String = "",
    val callerUid: String = "",
    val notificationDocId: String = "",
    val recipientUid: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

class MainActivity : ComponentActivity() {

    private var activeNotificationPayload by mutableStateOf<NotificationPayload?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NetworkConnectivityManager.initialize(applicationContext)
        ThemePreferenceManager.initialize(applicationContext)
        enableEdgeToEdge()
        if (savedInstanceState == null) {
            extractNotificationPayload(intent)
        }
        val launchedFromNotification = activeNotificationPayload != null ||
            !intent?.getStringExtra("call_action").isNullOrBlank()
        // Opens bounded non-blocking cold-start App Open Ad window (suppressed on rotation or call/notification launch),
        // gathers UMP consent, and initializes Mobile Ads immediately if cached consent already allows requests.
        if (savedInstanceState == null) {
            BondlyAdManager.onColdStartLaunch(
                activity = this,
                isSuppressedLaunch = launchedFromNotification
            )
        } else {
            BondlyAdManager.initializeAndGatherConsent(this)
        }
        setContent {
            val themeMode by ThemePreferenceManager.themeMode.collectAsState()
            val systemDark = isSystemInDarkTheme()
            val darkTheme = when (themeMode) {
                BondlyThemeMode.DARK -> true
                BondlyThemeMode.LIGHT -> false
                BondlyThemeMode.SYSTEM -> systemDark
            }
            BondlyTheme(darkTheme = darkTheme) {
                BondlyApp(
                    incomingNotification = activeNotificationPayload,
                    onConsumeNotification = { activeNotificationPayload = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractNotificationPayload(intent)
    }

    private fun extractNotificationPayload(intent: Intent?) {
        if (intent == null) return
        val type = intent.getStringExtra("notification_type") ?: intent.getStringExtra("type") ?: ""
        val targetId = intent.getStringExtra("target_id")
            ?: intent.getStringExtra("targetId")
            ?: intent.getStringExtra("callId")
            ?: ""
        val senderName = intent.getStringExtra("sender_name")
            ?: intent.getStringExtra("senderName")
            ?: intent.getStringExtra("callerName")
            ?: ""
        val callAction = intent.getStringExtra("call_action") ?: ""
        val callType = intent.getStringExtra("call_type") ?: intent.getStringExtra("callType") ?: ""
        val callerUid = intent.getStringExtra("caller_uid") ?: intent.getStringExtra("callerUid") ?: ""
        val notificationDocId = intent.getStringExtra("notification_doc_id")
            ?: intent.getStringExtra("notificationId")
            ?: ""
        val recipientUid = intent.getStringExtra("recipient_uid")
            ?: intent.getStringExtra("recipientUid")
            ?: ""
        if (type.isNotBlank() || targetId.isNotBlank()) {
            activeNotificationPayload = NotificationPayload(
                type = type,
                targetId = targetId,
                senderName = senderName,
                callAction = callAction,
                callType = callType,
                callerUid = callerUid,
                notificationDocId = notificationDocId,
                recipientUid = recipientUid
            )
        }
    }
}
