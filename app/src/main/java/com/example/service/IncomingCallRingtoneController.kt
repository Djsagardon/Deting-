package com.example.service

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.Ringtone
import android.media.RingtoneManager
import android.util.Log

/**
 * Thread-safe controller for Bondly's incoming call ringtone when the app
 * is actively ringing in the foreground (IncomingCallDialog).
 * Ensures ringtone starts once per callId, respects silent/vibrate modes,
 * and stops immediately upon Accept, Decline, Caller Cancel, or CallScreen entry.
 */
object IncomingCallRingtoneController {

    private const val TAG = "BondlyRingtoneCtrl"
    private val lock = Any()

    private var activeCallId: String? = null
    private var mediaPlayer: MediaPlayer? = null
    private var fallbackRingtone: Ringtone? = null

    fun start(context: Context, callId: String) {
        val cleanId = callId.trim()
        if (cleanId.isEmpty()) return

        synchronized(lock) {
            if (activeCallId == cleanId && (mediaPlayer?.isPlaying == true || fallbackRingtone?.isPlaying == true)) {
                return
            }
            stopLocked()

            val appCtx = context.applicationContext ?: context
            val audioManager = appCtx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
            if (audioManager != null && audioManager.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
                activeCallId = cleanId
                return
            }

            val ringtoneUri = try {
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            } catch (_: Exception) {
                null
            } ?: return

            try {
                val player = MediaPlayer().apply {
                    setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    setDataSource(appCtx, ringtoneUri)
                    isLooping = true
                    prepare()
                    start()
                }
                mediaPlayer = player
                activeCallId = cleanId
                return
            } catch (e: Exception) {
                Log.w(TAG, "MediaPlayer ringtone failed, trying Ringtone fallback: ${e.message}")
            }

            try {
                val ringtone = RingtoneManager.getRingtone(appCtx, ringtoneUri)
                ringtone?.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                ringtone?.play()
                fallbackRingtone = ringtone
                activeCallId = cleanId
            } catch (e: Exception) {
                Log.w(TAG, "Fallback ringtone failed: ${e.message}")
                stopLocked()
            }
        }
    }

    fun stop(callId: String? = null) {
        synchronized(lock) {
            val cleanId = callId?.trim().orEmpty()
            if (cleanId.isNotEmpty() && activeCallId != null && activeCallId != cleanId) {
                return
            }
            stopLocked()
        }
    }

    private fun stopLocked() {
        activeCallId = null
        try {
            mediaPlayer?.let { player ->
                if (player.isPlaying) {
                    player.stop()
                }
                player.reset()
                player.release()
            }
        } catch (_: Exception) {
        } finally {
            mediaPlayer = null
        }

        try {
            fallbackRingtone?.stop()
        } catch (_: Exception) {
        } finally {
            fallbackRingtone = null
        }
    }
}
