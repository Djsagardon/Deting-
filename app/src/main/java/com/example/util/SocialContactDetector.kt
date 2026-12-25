package com.example.util

import java.util.Locale

/**
 * Context-aware detector for external social media links, usernames, handles,
 * email addresses, off-platform invitations, and prohibited hashtags.
 *
 * Pure Kotlin with zero external/paid dependencies (Spark-plan friendly).
 */
object SocialContactDetector {

    enum class MatchKind {
        NONE,
        SOCIAL_LINK,
        SOCIAL_USERNAME,
        OFF_PLATFORM_REDIRECT,
        EXTERNAL_EMAIL,
        PROHIBITED_HASHTAG
    }

    data class Result(
        val isDetected: Boolean,
        val kind: MatchKind = MatchKind.NONE,
        val confidenceScore: Int = 0,
        val reasonCode: String = "",
        val humanReason: String = "",
        val redactedPreview: String = ""
    )

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF\\u00AD]")

    // Direct external social / messaging URLs
    private val SOCIAL_URL_REGEX = Regex(
        """(?i)(?:https?://)?(?:www\.|m\.|vm\.|mobile\.)?(?:""" +
            """instagram\.com|instagr\.am|""" +
            """facebook\.com|fb\.com|fb\.me|messenger\.com|""" +
            """snapchat\.com|""" +
            """t\.me|telegram\.me|telegram\.dog|""" +
            """wa\.me|chat\.whatsapp\.com|api\.whatsapp\.com|""" +
            """twitter\.com|x\.com|threads\.net|""" +
            """tiktok\.com|youtube\.com|youtu\.be|""" +
            """discord\.gg|discord\.com/invite|linkedin\.com/in""" +
            """)(?:/[^\s]*)?"""
    )

    // Obfuscated domain attempts like "i n s t a g r a m . c o m" or "t . m e / user"
    private val OBFUSCATED_DOMAIN_REGEX = Regex(
        """(?i)\b(?:i[\s._\-]*n[\s._\-]*s[\s._\-]*t[\s._\-]*a[\s._\-]*g[\s._\-]*r[\s._\-]*a[\s._\-]*m|""" +
            """f[\s._\-]*a[\s._\-]*c[\s._\-]*e[\s._\-]*b[\s._\-]*o[\s._\-]*o[\s._\-]*k|""" +
            """s[\s._\-]*n[\s._\-]*a[\s._\-]*p[\s._\-]*c[\s._\-]*h[\s._\-]*a[\s._\-]*t|""" +
            """t[\s._\-]*e[\s._\-]*l[\s._\-]*e[\s._\-]*g[\s._\-]*r[\s._\-]*a[\s._\-]*m|""" +
            """w[\s._\-]*h[\s._\-]*a[\s._\-]*t[\s._\-]*s[\s._\-]*a[\s._\-]*p[\s._\-]*p)(?:\s*\.\s*c[\s._\-]*o[\s._\-]*m|\s*\.\s*m[\s._\-]*e)?"""
    )

    // Platform + username/handle (handles spaces, colons, separators, "id", "handle", "is", etc.)
    private val PLATFORM_HANDLE_REGEX = Regex(
        """(?i)\b(?:instagram|insta|ig|facebook|fb|snapchat|snap|sc|telegram|tele|tg|whatsapp|whatsap|whtsapp|watsapp|wp|twitter|threads|tiktok|discord|youtube|yt)\b""" +
            """(?:\s+(?:id|user|username|handle|profile|link|account|ac|acc|name|is|pe|par|me|mein|on)){0,3}""" +
            """\s*[:=\-@]?\s*([a-zA-Z0-9][a-zA-Z0-9._]{2,31})"""
    )

    // Words that frequently follow "insta"/"fb"/"whatsapp" in harmless conversation
    private val BENIGN_FOLLOWING_WORDS = setOf(
        "and", "or", "but", "the", "for", "with", "not", "now", "here", "there",
        "too", "also", "very", "good", "bad", "cool", "fun", "app", "apps",
        "reel", "reels", "story", "stories", "post", "posts", "video", "videos",
        "photo", "photos", "pic", "pics", "page", "group", "chat", "call", "use",
        "using", "used", "have", "dont", "don", "never", "rarely", "off", "account",
        "profile", "deleted", "blocked", "active", "online", "offline", "much",
        "like", "love", "hate", "time", "today", "yesterday", "tomorrow", "only",
        "safe", "scam", "fake", "real", "nahi", "nhi", "nai", "hai", "hain",
        "kya", "tha", "thi", "mein", "par", "pe", "se", "ko", "bhi", "mera",
        "meri", "mere", "tum", "aap", "you", "your", "this", "that", "what",
        "why", "how", "when", "where", "which", "who", "please", "pls", "sorry",
        "sure", "yes", "yeah", "nope", "okay", "ok", "hmm", "bhai", "yaar", "bro"
    )

    // Explicit off-platform contact invitations
    private val OFF_PLATFORM_INVITE_REGEX = Regex(
        """(?i)\b(?:add\s+me|follow\s+me|dm\s+me|msg\s+me|message\s+me|text\s+me|ping\s+me|find\s+me|reach\s+me|talk\s+to\s+me|chat\s+with\s+me|contact\s+me|connect\s+with\s+me|hmu|hit\s+me\s+up|search\s+me|check\s+my)\s+""" +
            """(?:on|at|in|via)?\s*(?:insta|instagram|ig|fb|facebook|snap|snapchat|telegram|tg|whatsapp|whtsapp|whatsap|wp|twitter|discord|threads|outside|external)"""
    )

    // Disguised "i n s t a" / "t . m e" invitations with platform words spelled with spaces
    private val SPACED_PLATFORM_INVITE_REGEX = Regex(
        """(?i)(?:^|\s)(?:i\s+n\s+s\s+t\s+a|s\s+n\s+a\s+p|t\s+e\s+l\s+e\s+g\s+r\s+a\s+m|f\s+a\s+c\s+e\s+b\s+o\s+o\s+k|w\s+h\s+a\s+t\s+s\s+a\s+p\s+p|t\s*\.\s*m\s*e|w\s*a\s*\.\s*m\s*e)(?:\s|$|[:/])"""
    )

    // Standalone email addresses
    private val EMAIL_REGEX = Regex(
        """(?i)\b[a-z0-9._%+\-]+@[a-z0-9.\-]+\.[a-z]{2,}\b"""
    )

    // Standalone @username handles (guarded against harmless "@home", "@5pm", "@office", etc.)
    private val AT_HANDLE_REGEX = Regex(
        """(?<![a-zA-Z0-9._%+\-])@([a-zA-Z][a-zA-Z0-9._]{2,30})\b"""
    )

    private val BENIGN_AT_WORDS = setOf(
        "home", "work", "office", "school", "college", "cafe", "gym", "mall",
        "hotel", "station", "airport", "night", "morning", "evening", "afternoon",
        "noon", "midnight", "today", "tomorrow", "tonight", "weekend", "lunch",
        "dinner", "breakfast", "party", "beach", "park", "here", "there", "all",
        "everyone", "gmail", "yahoo", "outlook", "hotmail"
    )

    // Hashtags beginning with # (with harmless-context guards: #1, #123, C#, F#, hex colors)
    private val HASHTAG_REGEX = Regex(
        """(?<![a-zA-Z0-9&])#([a-zA-Z][a-zA-Z0-9_]{1,40})\b"""
    )

    private val HEX_COLOR_REGEX = Regex("""(?i)^(?:[0-9a-f]{3}|[0-9a-f]{6}|[0-9a-f]{8})$""")

    private val HARMLESS_HASH_PREFIX_WORDS = setOf(
        "order", "ticket", "ref", "id", "no", "num", "number", "room", "flat",
        "apt", "apartment", "house", "plot", "floor", "sector", "block", "gate",
        "bus", "train", "flight", "seat", "table", "page", "part", "ep", "episode",
        "chapter", "issue", "case", "bill", "invoice", "item", "color", "colour",
        "hex", "code", "tag"
    )

    fun analyze(rawText: String): Result {
        if (rawText.isBlank()) return Result(isDetected = false)

        val cleaned = rawText.replace(ZERO_WIDTH_REGEX, "")
        val lower = cleaned.lowercase(Locale.ROOT)

        // 1. Direct external social media / messaging links
        SOCIAL_URL_REGEX.find(cleaned)?.let {
            return Result(
                isDetected = true,
                kind = MatchKind.SOCIAL_LINK,
                confidenceScore = 96,
                reasonCode = "social_media_link",
                humanReason = "External social media or messaging link detected.",
                redactedPreview = redact(cleaned)
            )
        }

        // 2. Spaced / obfuscated platform names + invite context
        if (SPACED_PLATFORM_INVITE_REGEX.containsMatchIn(cleaned)) {
            return Result(
                isDetected = true,
                kind = MatchKind.OFF_PLATFORM_REDIRECT,
                confidenceScore = 88,
                reasonCode = "obfuscated_social_contact",
                humanReason = "Obfuscated social media or messaging platform reference detected.",
                redactedPreview = redact(cleaned)
            )
        }

        // 3. Explicit off-platform contact invitations ("add me on insta", "dm me on telegram")
        if (OFF_PLATFORM_INVITE_REGEX.containsMatchIn(cleaned)) {
            return Result(
                isDetected = true,
                kind = MatchKind.OFF_PLATFORM_REDIRECT,
                confidenceScore = 92,
                reasonCode = "off_platform_invitation",
                humanReason = "Attempt to redirect conversation to an external platform detected.",
                redactedPreview = redact(cleaned)
            )
        }

        // 4. Platform-qualified obfuscated domains (e.g. "i.n.s.t.a.g.r.a.m.com")
        OBFUSCATED_DOMAIN_REGEX.find(cleaned)?.let { m ->
            val raw = m.value.trim()
            val hasObfuscation = raw.any { it in "._- " }
            if (hasObfuscation || lower.contains(".com") || lower.contains(".me")) {
                return Result(
                    isDetected = true,
                    kind = MatchKind.SOCIAL_LINK,
                    confidenceScore = 90,
                    reasonCode = "obfuscated_social_domain",
                    humanReason = "Disguised external social media domain detected.",
                    redactedPreview = redact(cleaned)
                )
            }
        }

        // 5. Email addresses
        if (EMAIL_REGEX.containsMatchIn(cleaned)) {
            return Result(
                isDetected = true,
                kind = MatchKind.EXTERNAL_EMAIL,
                confidenceScore = 94,
                reasonCode = "external_email_address",
                humanReason = "External email address detected.",
                redactedPreview = redact(cleaned)
            )
        }

        // 6. Platform + username/handle ("insta: rohan.22", "snap id priya_99", "tg @rahul")
        for (match in PLATFORM_HANDLE_REGEX.findAll(cleaned)) {
            val fullMatch = match.value
            val candidateHandle = match.groupValues[1].lowercase(Locale.ROOT)
            val hasExplicitMarker = fullMatch.contains(':') || fullMatch.contains('=') ||
                fullMatch.contains('@') || fullMatch.contains(" id", ignoreCase = true) ||
                fullMatch.contains("username", ignoreCase = true) ||
                fullMatch.contains("handle", ignoreCase = true) ||
                fullMatch.contains("profile", ignoreCase = true) ||
                fullMatch.contains("link", ignoreCase = true) ||
                fullMatch.contains("account", ignoreCase = true)
            val looksLikeHandle = candidateHandle.contains('_') ||
                candidateHandle.contains('.') ||
                candidateHandle.any { it.isDigit() }
            if (candidateHandle !in BENIGN_FOLLOWING_WORDS && (hasExplicitMarker || looksLikeHandle)) {
                return Result(
                    isDetected = true,
                    kind = MatchKind.SOCIAL_USERNAME,
                    confidenceScore = if (hasExplicitMarker) 92 else 85,
                    reasonCode = "social_media_username",
                    humanReason = "External social media username or handle detected.",
                    redactedPreview = redact(cleaned)
                )
            }
        }

        // 7. Standalone @username handles (excluding harmless location/time contexts)
        for (match in AT_HANDLE_REGEX.findAll(cleaned)) {
            val handle = match.groupValues[1].lowercase(Locale.ROOT)
            val before = cleaned.substring(0, match.range.first).trimEnd().lowercase(Locale.ROOT)
            val isPriceOrMeet = before.endsWith("meet") || before.endsWith("meeting") ||
                before.endsWith("see you") || before.endsWith("reach") || before.endsWith("at")
            if (handle !in BENIGN_AT_WORDS && !(isPriceOrMeet && handle.length <= 6 && handle.none { it.isDigit() || it == '_' || it == '.' })) {
                return Result(
                    isDetected = true,
                    kind = MatchKind.SOCIAL_USERNAME,
                    confidenceScore = 84,
                    reasonCode = "external_handle",
                    humanReason = "External @username handle detected.",
                    redactedPreview = redact(cleaned)
                )
            }
        }

        // 8. Prohibited hashtags beginning with # (excluding harmless refs/colors/code labels)
        for (match in HASHTAG_REGEX.findAll(cleaned)) {
            val tag = match.groupValues[1]
            // Ignore hex colors like #FFD700 or #000000
            val before = cleaned.substring(0, match.range.first).trimEnd()
            val prevWord = before.split(Regex("\\s+")).lastOrNull()?.lowercase(Locale.ROOT)
                ?.trimEnd(':', '-', '.', ',')
            val isHexColor = HEX_COLOR_REGEX.matches(tag) &&
                (prevWord == "color" || prevWord == "colour" || prevWord == "hex" || tag.all { it in '0'..'9' || it in 'A'..'F' || it in 'a'..'f' } && tag.any { it.isDigit() } && tag.length == 6)
            val isHarmlessRef = prevWord != null && prevWord in HARMLESS_HASH_PREFIX_WORDS
            if (!isHexColor && !isHarmlessRef) {
                return Result(
                    isDetected = true,
                    kind = MatchKind.PROHIBITED_HASHTAG,
                    confidenceScore = 85,
                    reasonCode = "prohibited_hashtag",
                    humanReason = "Hashtag (#) promotion or tag is not permitted in Mini Match chat.",
                    redactedPreview = redact(cleaned)
                )
            }
        }

        return Result(isDetected = false)
    }

    fun redact(text: String): String {
        return text
            .replace(SOCIAL_URL_REGEX, "[REDACTED LINK]")
            .replace(EMAIL_REGEX, "[REDACTED EMAIL]")
            .replace(OFF_PLATFORM_INVITE_REGEX, "[REDACTED CONTACT]")
            .replace(PLATFORM_HANDLE_REGEX) { m ->
                val full = m.value
                val candidate = m.groupValues[1]
                val candidateLower = candidate.lowercase(Locale.ROOT)
                val hasExplicitMarker = full.contains(':') || full.contains('=') ||
                    full.contains('@') || full.contains(" id", ignoreCase = true) ||
                    full.contains("username", ignoreCase = true) ||
                    full.contains("handle", ignoreCase = true) ||
                    full.contains("profile", ignoreCase = true) ||
                    full.contains("link", ignoreCase = true) ||
                    full.contains("account", ignoreCase = true)
                val looksLikeHandle = candidateLower.contains('_') ||
                    candidateLower.contains('.') ||
                    candidateLower.any { it.isDigit() }
                if (candidateLower !in BENIGN_FOLLOWING_WORDS && (hasExplicitMarker || looksLikeHandle)) {
                    val idx = full.lastIndexOf(candidate)
                    if (idx >= 0) full.substring(0, idx) + "[REDACTED HANDLE]" else "[REDACTED HANDLE]"
                } else {
                    full
                }
            }
            .replace(AT_HANDLE_REGEX) { m ->
                val h = m.groupValues[1].lowercase(Locale.ROOT)
                if (h in BENIGN_AT_WORDS) m.value else "[REDACTED HANDLE]"
            }
            .replace(HASHTAG_REGEX) { m ->
                if (HEX_COLOR_REGEX.matches(m.groupValues[1]) && m.groupValues[1].any { it.isDigit() } && m.groupValues[1].length == 6) {
                    m.value
                } else {
                    "[REDACTED TAG]"
                }
            }
            .take(500)
    }
}
