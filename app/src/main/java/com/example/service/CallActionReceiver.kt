package com.example.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.example.data.repository.BondlyRepository
import com.example.util.NetworkConnectivityManager
import com.google.firebase.Firebase
import com.google.firebase.auth.auth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Handles background notification actions (such as Declining an incoming call)
 * directly from the system notification drawer without launching an Activity trampoline.
 */
class CallActionReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_DECLINE_CALL = "com.example.bondly.ACTION_DECLINE_CALL"
        const val EXTRA_CALL_ID = "extra_call_id"
        const val EXTRA_NOTIFICATION_DOC_ID = "extra_notification_doc_id"
        private const val TAG = "BondlyCallActionRx"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != ACTION_DECLINE_CALL) return
        val callId = intent.getStringExtra(EXTRA_CALL_ID)?.trim().orEmpty()
        val notifDocId = intent.getStringExtra(EXTRA_NOTIFICATION_DOC_ID)?.trim().orEmpty()
        if (callId.isEmpty()) return

        IncomingCallRingtoneController.stop(callId)
        BondlyNotificationManager.cancelCallNotification(context, callId)
        val pendingResult = goAsync()
        NetworkConnectivityManager.initialize(context.applicationContext)

        CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            try {
                if (Firebase.auth.currentUser != null) {
                    val repository = BondlyRepository()
                    withTimeoutOrNull(4500L) {
                        repository.updateCallStatus(callId, "rejected", bypassConnectivityCheck = true)
                        if (notifDocId.isNotEmpty()) {
                            repository.markNotificationAsRead(notifDocId)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Decline call action failed for callId=$callId: ${e.message}")
            } finally {
                pendingResult.finish()
            }
        }
    }
}
