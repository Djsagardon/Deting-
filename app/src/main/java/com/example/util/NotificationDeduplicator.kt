package com.example.util

import android.content.Context
import org.json.JSONArray

/**
 * Bounded, persistent per-account notification deduplicator so neither FCM delivery,
 * Firestore snapshot listeners, nor offline reconnect catch-up ever re-alerts
 * an already handled or delivered notification.
 */
object NotificationDeduplicator {

    private const val PREFS_NAME = "bondly_notification_dedup_v1"
    private const val MAX_KEYS_PER_USER = 250
    private val lock = Any()

    /**
     * Records [notificationKey] for [uid]. Returns `true` if this key is new (should display),
     * or `false` if already handled for this account.
     */
    fun markIfNew(context: Context, uid: String, notificationKey: String): Boolean {
        val cleanUid = uid.trim()
        val cleanKey = notificationKey.trim()
        if (cleanUid.isEmpty() || cleanKey.isEmpty()) return true

        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val list = loadKeysLocked(prefs.getString(prefKey(cleanUid), null))
            if (list.contains(cleanKey)) {
                return false
            }
            list.add(cleanKey)
            while (list.size > MAX_KEYS_PER_USER) {
                list.removeAt(0)
            }
            prefs.edit().putString(prefKey(cleanUid), serializeKeys(list)).apply()
            return true
        }
    }

    fun hasHandled(context: Context, uid: String, notificationKey: String): Boolean {
        val cleanUid = uid.trim()
        val cleanKey = notificationKey.trim()
        if (cleanUid.isEmpty() || cleanKey.isEmpty()) return false
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val list = loadKeysLocked(prefs.getString(prefKey(cleanUid), null))
            return list.contains(cleanKey)
        }
    }

    fun clearForUser(context: Context, uid: String) {
        val cleanUid = uid.trim()
        if (cleanUid.isEmpty()) return
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs.edit().remove(prefKey(cleanUid)).apply()
        }
    }

    private fun prefKey(uid: String): String = "handled_keys_$uid"

    private fun loadKeysLocked(rawJson: String?): MutableList<String> {
        if (rawJson.isNullOrBlank()) return mutableListOf()
        return try {
            val array = JSONArray(rawJson)
            MutableList(array.length()) { idx -> array.optString(idx) }
                .filter { it.isNotBlank() }
                .toMutableList()
        } catch (_: Exception) {
            mutableListOf()
        }
    }

    private fun serializeKeys(keys: List<String>): String {
        val array = JSONArray()
        keys.forEach { array.put(it) }
        return array.toString()
    }
}
