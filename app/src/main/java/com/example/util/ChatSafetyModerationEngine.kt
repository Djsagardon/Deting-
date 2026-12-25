package com.example.util

import java.util.Locale

/**
 * Unified Mini Match Chat Safety, Content Moderation & Social Contact Protection engine.
 *
 * Orchestrates:
 * 1. AbuseAndSafetyClassifier (threats, hate speech, sexual harassment, insults, bullying)
 * 2. ContactProtectionDetector (Indian phone numbers, +91, obfuscated/word-encoded numbers)
 * 3. SocialContactDetector (social links, usernames, @handles, emails, #hashtags, redirects)
 *
 * Strictly dating-friendly, zero paid/third-party APIs, Firebase Spark compatible.
 */
object ChatSafetyModerationEngine {

    const val COMMUNITY_SAFETY_TITLE = "Community Safety Warning"
    const val COMMUNITY_SAFETY_BODY =
        "Your message appears to violate Mini Match's community guidelines.\n\n" +
            "We allow romantic, friendly, and respectful conversations, but abusive language, " +
            "harassment, personal contact sharing, and external social media promotion are not permitted.\n\n" +
            "Your message was not delivered and has been submitted for moderator review.\n\n" +
            "Please communicate respectfully and follow our community guidelines."

    const val URGENT_SAFETY_TITLE = "Urgent Safety Warning"
    const val URGENT_SAFETY_BODY =
        "Your message was blocked because it may contain threatening, coercive, hateful, or severely harassing content.\n\n" +
            "Mini Match welcomes romantic and respectful conversations, but serious safety violations are not permitted. " +
            "This message was not delivered and has been escalated for priority moderator review.\n\n" +
            "Repeated violations may lead to temporary restrictions or account suspension after review."

    const val SOCIAL_CONTACT_TITLE = "External Contact Warning"
    const val SOCIAL_CONTACT_BODY =
        "Your message appears to contain an external social media link, username, email address, or promotional hashtag.\n\n" +
            "To help keep your privacy and conversations safe on Mini Match, sharing external social handles, " +
            "redirecting chats off the app, and posting hashtags are not permitted. This message was not delivered " +
            "and has been submitted for moderator review.\n\n" +
            "Please continue your conversation respectfully inside Mini Match."

    const val PRIVACY_DISCLOSURE_CHAT =
        "Messages are screened automatically for safety, phone numbers, and external social links. " +
            "Flagged attempts may be reviewed by moderators. Respectful romantic chats are always welcome."

    enum class ViolationCategory(val wireValue: String) {
        NONE("none"),
        PHONE_NUMBER("phone_number"),
        SOCIAL_MEDIA("social_media"),
        HASHTAG("hashtag"),
        EXTERNAL_CONTACT("external_contact"),
        ABUSIVE_LANGUAGE("abusive_language"),
        HARASSMENT("harassment"),
        THREAT_OR_COERCION("threat_or_coercion"),
        HATE_SPEECH("hate_speech"),
        SEXUAL_HARASSMENT("sexual_harassment")
    }

    enum class SeverityLevel(val wireValue: String) {
        NONE("NONE"),
        LOW("LOW"),
        MEDIUM("MEDIUM"),
        HIGH("HIGH")
    }

    data class ModerationDecision(
        val isBlocked: Boolean,
        val shouldReport: Boolean,
        val category: ViolationCategory = ViolationCategory.NONE,
        val severity: SeverityLevel = SeverityLevel.NONE,
        val confidenceScore: Int = 0,
        val reasonCode: String = "",
        val humanReason: String = "",
        val redactedPreview: String = "",
        val warningTitle: String = "",
        val warningBody: String = "",
        val priority: String = "normal" // "normal" | "escalated"
    )

    /**
     * Evaluates a chat message before delivery (or edit, if added in the future).
     * Admins bypass automated moderation checks.
     */
    fun evaluateMessage(text: String, isAdmin: Boolean = false): ModerationDecision {
        if (isAdmin || text.isBlank()) {
            return ModerationDecision(isBlocked = false, shouldReport = false)
        }

        // 1. Check severe harmful behavior first (threats, hate speech, sexual coercion, insults, bullying)
        val abuseResult = AbuseAndSafetyClassifier.analyze(text)
        if (abuseResult.shouldBlock) {
            val mappedCategory = when (abuseResult.category) {
                AbuseAndSafetyClassifier.Category.THREAT_OR_COERCION -> ViolationCategory.THREAT_OR_COERCION
                AbuseAndSafetyClassifier.Category.HATE_SPEECH -> ViolationCategory.HATE_SPEECH
                AbuseAndSafetyClassifier.Category.SEXUAL_HARASSMENT -> ViolationCategory.SEXUAL_HARASSMENT
                AbuseAndSafetyClassifier.Category.HARASSMENT -> ViolationCategory.HARASSMENT
                else -> ViolationCategory.ABUSIVE_LANGUAGE
            }
            val severity = when (abuseResult.severity) {
                AbuseAndSafetyClassifier.Severity.HIGH -> SeverityLevel.HIGH
                AbuseAndSafetyClassifier.Severity.MEDIUM -> SeverityLevel.MEDIUM
                else -> SeverityLevel.LOW
            }
            val isHigh = severity == SeverityLevel.HIGH
            val safePreview = redactForModeration(text)
            return ModerationDecision(
                isBlocked = true,
                shouldReport = true,
                category = mappedCategory,
                severity = severity,
                confidenceScore = abuseResult.confidenceScore.coerceIn(0, 100),
                reasonCode = abuseResult.reasonCode,
                humanReason = abuseResult.humanReason,
                redactedPreview = safePreview,
                warningTitle = if (isHigh) URGENT_SAFETY_TITLE else COMMUNITY_SAFETY_TITLE,
                warningBody = if (isHigh) URGENT_SAFETY_BODY else COMMUNITY_SAFETY_BODY,
                priority = if (isHigh) "escalated" else "normal"
            )
        }

        // 2. Check phone number sharing (Indian numbers, +91, obfuscated, word-encoded, phone links)
        val phoneResult = ContactProtectionDetector.analyze(text)
        if (phoneResult.isBlocked) {
            return ModerationDecision(
                isBlocked = true,
                shouldReport = true,
                category = ViolationCategory.PHONE_NUMBER,
                severity = SeverityLevel.MEDIUM,
                confidenceScore = phoneResult.confidenceScore.coerceIn(0, 100),
                reasonCode = phoneResult.reasonCode,
                humanReason = phoneResult.humanReason,
                redactedPreview = phoneResult.redactedPreview,
                warningTitle = ContactProtectionDetector.WARNING_TITLE,
                warningBody = ContactProtectionDetector.WARNING_BODY,
                priority = "normal"
            )
        }

        // 3. Check external social media links, usernames, emails, off-platform redirects & hashtags
        val socialResult = SocialContactDetector.analyze(text)
        if (socialResult.isDetected) {
            val category = when (socialResult.kind) {
                SocialContactDetector.MatchKind.PROHIBITED_HASHTAG -> ViolationCategory.HASHTAG
                SocialContactDetector.MatchKind.EXTERNAL_EMAIL -> ViolationCategory.EXTERNAL_CONTACT
                else -> ViolationCategory.SOCIAL_MEDIA
            }
            return ModerationDecision(
                isBlocked = true,
                shouldReport = true,
                category = category,
                severity = SeverityLevel.MEDIUM,
                confidenceScore = socialResult.confidenceScore.coerceIn(0, 100),
                reasonCode = socialResult.reasonCode,
                humanReason = socialResult.humanReason,
                redactedPreview = socialResult.redactedPreview,
                warningTitle = SOCIAL_CONTACT_TITLE,
                warningBody = SOCIAL_CONTACT_BODY,
                priority = "normal"
            )
        }

        return ModerationDecision(isBlocked = false, shouldReport = false)
    }

    /**
     * Minimizes stored personal information in moderation reports by redacting
     * phone numbers, emails, links, and handles while preserving enough context
     * for moderators to review abusive/threatening content accurately.
     */
    fun redactForModeration(text: String): String {
        val phoneRedacted = ContactProtectionDetector.redactPhoneMatches(text)
        return SocialContactDetector.redact(phoneRedacted).take(500)
    }

    fun warningTextForDecision(decision: ModerationDecision, violationCount: Int): String {
        val base = decision.warningBody.ifBlank { COMMUNITY_SAFETY_BODY }
        return if (violationCount >= 2) {
            "$base\n\n${String.format(Locale.US, ContactProtectionDetector.REPEAT_VIOLATION_NOTICE, violationCount)}"
        } else {
            base
        }
    }
}

/**
 * Returned inside Result.failure when automated chat safety or contact protection
 * blocks a message before delivery.
 */
class ChatModerationBlockedException(
    val decision: ChatSafetyModerationEngine.ModerationDecision,
    val violationCount: Int = 1,
    val reportId: String = ""
) : Exception(ChatSafetyModerationEngine.warningTextForDecision(decision, violationCount))
