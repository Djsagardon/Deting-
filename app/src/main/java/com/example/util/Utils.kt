package com.example.util

import com.example.data.model.UserProfile
import java.util.regex.Pattern

enum class OperationType {
    READ, WRITE, DELETE, CALL
}

object FirestoreErrorHandler {
    fun getReadableError(error: Exception?, operation: OperationType = OperationType.READ): String {
        val msg = error?.message ?: ""
        return when {
            msg.contains("PERMISSION_DENIED", ignoreCase = true) ->
                "Action not permitted. Please complete your profile or check your permissions."
            msg.contains("UNAVAILABLE", ignoreCase = true) ->
                "Network connection lost. Please check your internet connection."
            else -> error?.localizedMessage ?: "Something went wrong. Please try again."
        }
    }
}

object ContactSharingFilter {
    private val PHONE_PATTERN = Pattern.compile("(\\+?[0-9]{1,3}[- .]?)?([0-9]{10}|[0-9]{3}[- .][0-9]{3}[- .][0-9]{4})")
    private val INSTA_PATTERN = Pattern.compile("(?i)(insta|ig|snap|telegram|wa\\.me|whatsapp|t\\.me)[\\s:@]+[a-zA-Z0-9_.]+")

    data class CheckResult(
        val isRestricted: Boolean,
        val reason: String = ""
    )

    fun checkMessage(text: String, userLevel: Int, isAdmin: Boolean = false): CheckResult {
        if (isAdmin) {
            return CheckResult(false)
        }
        if (userLevel < 2) {
            if (PHONE_PATTERN.matcher(text).find()) {
                return CheckResult(true, "Sharing mobile numbers is unlocked at Level 2. Keep conversations on Bondly for your safety!")
            }
            if (INSTA_PATTERN.matcher(text).find()) {
                return CheckResult(true, "Sharing external handles requires Level 2. Bondly protects your privacy until trust is built.")
            }
        }
        return CheckResult(false)
    }
}

object UserLevelManager {
    data class LevelInfo(
        val level: Int,
        val title: String,
        val perk: String,
        val minDays: Int
    )

    val levels = listOf(
        LevelInfo(1, "Newcomer", "Browse profiles & message matches", 0),
        LevelInfo(2, "Verified Bond", "Unlock voice/video calling & contact sharing", 3),
        LevelInfo(3, "Active Connector", "Priority in discovery & daily match boost", 7),
        LevelInfo(4, "Trusted Companion", "Unlimited daily likes & profile badge", 14),
        LevelInfo(5, "Bondly Star", "VIP badge, premium discovery & all perks", 30)
    )

    data class ProgressionStatus(
        val currentLevel: Int,
        val currentLevelName: String,
        val overallProgressFraction: Float,
        val isVoiceCallAllowed: Boolean,
        val isVideoCallAllowed: Boolean
    )

    fun calculateProgression(profile: UserProfile): ProgressionStatus {
        if (profile.isAdmin) {
            return ProgressionStatus(
                currentLevel = 5,
                currentLevelName = "Level 5 · Bondly Exclusive Account",
                overallProgressFraction = 1f,
                isVoiceCallAllowed = true,
                isVideoCallAllowed = true
            )
        }
        val level = calculateLevel(profile)
        val levelName = when (level) {
            1 -> "Level 1 · New Member"
            2 -> "Level 2 · Verified Member"
            3 -> "Level 3 · Trusted Connector"
            4 -> "Level 4 · Companion"
            else -> "Level 5 · Bondly Star"
        }
        val progress = (profile.activeDaysCount / 15f).coerceIn(0.1f, 1f)
        return ProgressionStatus(
            currentLevel = level,
            currentLevelName = levelName,
            overallProgressFraction = progress,
            isVoiceCallAllowed = level >= 2,
            isVideoCallAllowed = level >= 3
        )
    }

    fun calculateLevel(profile: UserProfile): Int {
        if (profile.isAdmin) return 5
        val days = profile.activeDaysCount
        return when {
            days >= 30 && profile.profileCompleted -> 5
            days >= 14 && profile.profileCompleted -> 4
            days >= 7 && profile.profileCompleted -> 3
            days >= 3 -> 2
            else -> 1
        }
    }
}

object AsiaKolkataTime {
    private val IST_ZONE = java.util.TimeZone.getTimeZone("Asia/Kolkata")

    fun todayDateKey(nowMillis: Long = System.currentTimeMillis()): String {
        val formatter = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply {
            timeZone = IST_ZONE
        }
        return formatter.format(java.util.Date(nowMillis))
    }

    fun formatRelativeMessageTime(timestamp: com.google.firebase.Timestamp?, nowMillis: Long = System.currentTimeMillis()): String {
        val date = timestamp?.toDate() ?: return ""
        val calNow = java.util.Calendar.getInstance(IST_ZONE).apply { timeInMillis = nowMillis }
        val calMsg = java.util.Calendar.getInstance(IST_ZONE).apply { time = date }

        val sameYear = calNow.get(java.util.Calendar.YEAR) == calMsg.get(java.util.Calendar.YEAR)
        val sameDay = sameYear && calNow.get(java.util.Calendar.DAY_OF_YEAR) == calMsg.get(java.util.Calendar.DAY_OF_YEAR)

        if (sameDay) {
            return java.text.SimpleDateFormat("h:mm a", java.util.Locale.US).apply {
                timeZone = IST_ZONE
            }.format(date)
        }

        val calYesterday = java.util.Calendar.getInstance(IST_ZONE).apply {
            timeInMillis = nowMillis
            add(java.util.Calendar.DAY_OF_YEAR, -1)
        }
        val isYesterday = calYesterday.get(java.util.Calendar.YEAR) == calMsg.get(java.util.Calendar.YEAR) &&
            calYesterday.get(java.util.Calendar.DAY_OF_YEAR) == calMsg.get(java.util.Calendar.DAY_OF_YEAR)
        if (isYesterday) {
            return "Yesterday"
        }

        val pattern = if (sameYear) "dd MMM" else "dd MMM yyyy"
        return java.text.SimpleDateFormat(pattern, java.util.Locale.US).apply {
            timeZone = IST_ZONE
        }.format(date)
    }
}

object GenderDiscoveryPolicy {
    private val FEMALE_VALUES = listOf("Woman", "Female", "Women", "woman", "female", "FEMALE", "WOMAN")
    private val MALE_VALUES = listOf("Man", "Male", "Men", "man", "male", "MALE", "MAN")
    private val OTHER_VALUES = listOf("Other", "other", "Non-binary", "non-binary", "Nonbinary", "nonbinary", "OTHER")

    /**
     * Normalizes raw gender strings into "male", "female", "other", or "" (blank/missing/unknown).
     * Blank, missing, or unknown values are NEVER mapped to "other".
     */
    fun normalizeGenderCategory(rawGender: String?): String {
        return when (rawGender?.trim()?.lowercase(java.util.Locale.ROOT)) {
            "male", "man", "men", "m" -> "male"
            "female", "woman", "women", "f" -> "female"
            "other", "non-binary", "nonbinary", "non binary" -> "other"
            else -> ""
        }
    }

    /**
     * Bondly Discover gender policy:
     * - Male users discover eligible Female + Other/Non-binary profiles.
     * - Female users discover eligible Male + Other/Non-binary profiles.
     * - Other/Non-binary users discover eligible Male + Female + Other profiles by default,
     *   or Female+Other / Male+Other if they explicitly set datingPreference to Women / Men.
     * - Blank, missing, or unknown genders return an empty list and are excluded from Discover.
     */
    fun allowedTargetGendersFor(viewerGender: String?, viewerPreference: String? = null): List<String> {
        return when (normalizeGenderCategory(viewerGender)) {
            "male" -> FEMALE_VALUES + OTHER_VALUES
            "female" -> MALE_VALUES + OTHER_VALUES
            "other" -> when (viewerPreference?.trim()?.lowercase(java.util.Locale.ROOT)) {
                "women", "woman", "female" -> FEMALE_VALUES + OTHER_VALUES
                "men", "man", "male" -> MALE_VALUES + OTHER_VALUES
                else -> MALE_VALUES + FEMALE_VALUES + OTHER_VALUES
            }
            else -> emptyList()
        }
    }

    fun isEligibleDiscoverGender(
        viewerGender: String?,
        candidateGender: String?,
        viewerPreference: String? = null
    ): Boolean {
        val viewer = normalizeGenderCategory(viewerGender)
        val candidate = normalizeGenderCategory(candidateGender)
        if (viewer.isEmpty() || candidate.isEmpty()) return false
        return when (viewer) {
            "male" -> candidate == "female" || candidate == "other"
            "female" -> candidate == "male" || candidate == "other"
            "other" -> when (viewerPreference?.trim()?.lowercase(java.util.Locale.ROOT)) {
                "women", "woman", "female" -> candidate == "female" || candidate == "other"
                "men", "man", "male" -> candidate == "male" || candidate == "other"
                else -> candidate == "male" || candidate == "female" || candidate == "other"
            }
            else -> false
        }
    }
}

