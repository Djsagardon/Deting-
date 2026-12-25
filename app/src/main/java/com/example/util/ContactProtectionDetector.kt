package com.example.util

import java.util.Locale

/**
 * Confidence-based detector for Indian mobile numbers and obfuscated phone-number
 * sharing attempts inside Mini Match chat messages.
 *
 * Pure Kotlin (no Android framework dependencies) so it can be unit-tested directly
 * on the JVM and shared identically across send/edit validation paths.
 */
object ContactProtectionDetector {

    const val WARNING_TITLE = "Privacy & Safety Warning"
    const val WARNING_BODY =
        "Your message contains a phone number or personal contact information.\n\n" +
            "Sharing personal contact details can put your privacy and personal safety at risk. " +
            "This message was not delivered and has been submitted for moderator review.\n\n" +
            "Please do not share phone numbers or personal contact information on Mini Match."

    const val REPEAT_VIOLATION_NOTICE =
        "This is a repeated contact-sharing warning (attempt #%d). " +
            "Further attempts may lead to temporary chat restrictions after moderator review."

    const val PRIVACY_DISCLOSURE_SHORT =
        "Automated detection checks messages for phone numbers to help protect your privacy. " +
            "Flagged attempts may be reviewed by moderators."

    const val HIGH_CONFIDENCE_THRESHOLD = 80
    const val MEDIUM_CONFIDENCE_THRESHOLD = 55

    enum class ConfidenceLevel {
        NONE,
        LOW,
        MEDIUM,
        HIGH
    }

    data class DetectionResult(
        val isBlocked: Boolean,
        val confidence: ConfidenceLevel,
        val confidenceScore: Int,
        val reasonCode: String = "",
        val humanReason: String = "",
        val redactedPreview: String = ""
    )

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF\\u00AD]")
    private val KEYCAP_COMBINING_REGEX = Regex("([0-9])\\uFE0F?\\u20E3")

    private val CONTACT_KEYWORD_REGEX = Regex(
        """\b(call|ring|dial|phone|ph|mob|mobile|num|number|no\.?|contact|whatsapp|whtsapp|whatsap|watsapp|wa|text\s*me|msg\s*me|reach\s*me|ping\s*me|my\s+id|cell|sim|tel)\b""",
        RegexOption.IGNORE_CASE
    )

    private val PHONE_LINK_REGEX = Regex(
        """(?i)(?:https?://)?(?:wa\.me/|api\.whatsapp\.com/send\?(?:[^&\s]*&)*phone=|tel:)[+\s%\d\-().]{8,22}"""
    )

    // Standard +91 / 0091 / 91 prefixed Indian mobile numbers with arbitrary separators
    private val PREFIXED_INDIAN_MOBILE_REGEX = Regex(
        """(?<!\d)(?:\+\s*9\s*1|0\s*0\s*9\s*1|(?<!\w)9\s*1)[\s\-_./\\,()|*:;•·~]{0,5}([6-9](?:[\s\-_./\\,()|*:;•·~]{0,4}\d){9})(?!\d)"""
    )

    // Optional leading 0 followed by 10-digit Indian mobile number [6-9]XXXXXXXXX with separators
    private val PLAIN_OR_SEPARATED_INDIAN_MOBILE_REGEX = Regex(
        """(?<!\d)(?:0[\s\-_./\\,()|*:;•·~]{0,3})?([6-9](?:[\s\-_./\\,()|*:;•·~]{0,4}\d){9})(?!\d)"""
    )

    // 10-digit number starting with 0-5 (flagged only with strong contact keyword context)
    private val CONTEXTUAL_10_DIGIT_REGEX = Regex(
        """(?<!\d)(\d(?:[\s\-_./\\,()|*:;•·~]{0,3}\d){9})(?!\d)"""
    )

    // Common false-positive patterns to ignore before aggressive checks
    private val DATE_LIKE_REGEX = Regex(
        """^\s*(?:\d{1,2}[/\-.]\d{1,2}[/\-.]\d{2,4}|\d{4}[/\-.]\d{1,2}[/\-.]\d{1,2})\s*$"""
    )
    private val CURRENCY_CONTEXT_REGEX = Regex(
        """(?i)(?:₹|rs\.?|inr|\$|usd|eur|€|gbp|£)\s*[\d,.\s]+$"""
    )
    private val PURE_DATE_FRAGMENT_REGEX = Regex(
        """(?<!\d)(?:\d{1,2}[/\-.]\d{1,2}[/\-.]\d{4}|\d{4}[/\-.]\d{1,2}[/\-.]\d{1,2})(?!\d)"""
    )
    private val TIMESTAMP_LIKE_REGEX = Regex(
        """(?<!\d)\d{4}-\d{2}-\d{2}[T ]\d{2}:\d{2}(?::\d{2})?(?!\d)"""
    )

    // Strict number words (safe even with slightly weaker context)
    private val STRONG_WORD_TO_DIGIT = mapOf(
        "zero" to "0",
        "zer0" to "0",
        "zro" to "0",
        "shunya" to "0",
        "sunya" to "0",
        "one" to "1",
        "ek" to "1",
        "two" to "2",
        "three" to "3",
        "teen" to "3",
        "four" to "4",
        "char" to "4",
        "five" to "5",
        "paanch" to "5",
        "panch" to "5",
        "six" to "6",
        "chhe" to "6",
        "che" to "6",
        "chhah" to "6",
        "seven" to "7",
        "saat" to "7",
        "sat" to "7",
        "eight" to "8",
        "aath" to "8",
        "ath" to "8",
        "nine" to "9",
        "nain" to "9",
        "nau" to "9"
    )

    // Ambiguous homophones (only accepted inside an active digit/word run)
    private val WEAK_WORD_TO_DIGIT = mapOf(
        "oh" to "0",
        "o" to "0",
        "to" to "2",
        "too" to "2",
        "tu" to "2",
        "do" to "2",
        "for" to "4",
        "no" to "9",
        "i" to "1",
        "l" to "1"
    )

    private val REPEAT_WORDS = mapOf(
        "double" to 2,
        "dbl" to 2,
        "triple" to 3,
        "trpl" to 3
    )

    private val CONNECTOR_FILLERS = setOf(
        "dash", "hyphen", "space", "dot", "plus", "and"
    )

    /**
     * Analyzes a chat message for Indian mobile numbers and obvious disguised
     * phone-number sharing attempts.
     */
    fun analyze(rawText: String): DetectionResult {
        if (rawText.isBlank()) {
            return DetectionResult(
                isBlocked = false,
                confidence = ConfidenceLevel.NONE,
                confidenceScore = 0,
                redactedPreview = ""
            )
        }

        val hasContactKeyword = CONTACT_KEYWORD_REGEX.containsMatchIn(rawText)
        val normalized = normalizeCharacters(rawText)
        val trimmed = normalized.trim()

        // Fast-path skip for simple pure date strings
        if (DATE_LIKE_REGEX.matches(trimmed) && !hasContactKeyword) {
            return DetectionResult(
                isBlocked = false,
                confidence = ConfidenceLevel.NONE,
                confidenceScore = 0,
                redactedPreview = ""
            )
        }

        // 1. WhatsApp / tel: links carrying a phone number
        PHONE_LINK_REGEX.find(normalized)?.let { match ->
            val digits = match.value.filter { it.isDigit() }
            if (digits.length >= 10) {
                return buildBlockedResult(
                    score = 98,
                    reasonCode = "whatsapp_phone_link",
                    humanReason = "Phone number link detected (WhatsApp or tel: URL).",
                    rawText = rawText,
                    redacted = redactPhoneMatches(normalized)
                )
            }
        }

        // Remove unambiguous date/timestamp substrings before numeric scanning
        val dateStripped = normalized
            .replace(TIMESTAMP_LIKE_REGEX, " ")
            .replace(PURE_DATE_FRAGMENT_REGEX, " ")

        // 2. Explicit +91 / 0091 / 91 prefixed Indian mobile number
        PREFIXED_INDIAN_MOBILE_REGEX.find(dateStripped)?.let { match ->
            val digitsOnly = match.groupValues[1].filter { it.isDigit() }
            if (digitsOnly.length == 10 && digitsOnly[0] in '6'..'9') {
                val hasSeparators = match.value.any { !it.isDigit() && it != '+' }
                val score = if (hasSeparators) 96 else 99
                return buildBlockedResult(
                    score = score,
                    reasonCode = "indian_mobile_plus91",
                    humanReason = if (hasSeparators) {
                        "Formatted Indian mobile number (+91) detected."
                    } else {
                        "Indian mobile number with +91 country code detected."
                    },
                    rawText = rawText,
                    redacted = redactPhoneMatches(normalized)
                )
            }
        }

        // 3. Standard or separated 10-digit Indian mobile number starting with 6-9
        PLAIN_OR_SEPARATED_INDIAN_MOBILE_REGEX.find(dateStripped)?.let { match ->
            val candidate = match.groupValues[1]
            val digitsOnly = candidate.filter { it.isDigit() }
            if (digitsOnly.length == 10 && digitsOnly[0] in '6'..'9') {
                // Guard against currency values like "Rs. 9,87,65,43,210"
                val beforeMatch = dateStripped.substring(0, match.range.first).trimEnd()
                val looksLikeCurrency = CURRENCY_CONTEXT_REGEX.containsMatchIn(beforeMatch + candidate) && !hasContactKeyword
                val isTrivialRepeating = digitsOnly.toSet().size == 1 && !hasContactKeyword
                val separatorCount = candidate.count { !it.isDigit() }
                if (!looksLikeCurrency && !isTrivialRepeating) {
                    val reasonCode: String
                    val humanReason: String
                    val score: Int
                    when {
                        separatorCount == 0 -> {
                            reasonCode = "indian_mobile_10digit"
                            humanReason = "10-digit Indian mobile number detected."
                            score = 95
                        }
                        separatorCount >= 4 -> {
                            reasonCode = "obfuscated_separators"
                            humanReason = "Phone number disguised with separators detected."
                            score = if (hasContactKeyword) 95 else 88
                        }
                        else -> {
                            reasonCode = "formatted_phone_number"
                            humanReason = "Formatted Indian mobile number (spaces/hyphens) detected."
                            score = if (hasContactKeyword) 94 else 90
                        }
                    }
                    return buildBlockedResult(
                        score = score,
                        reasonCode = reasonCode,
                        humanReason = humanReason,
                        rawText = rawText,
                        redacted = redactPhoneMatches(normalized)
                    )
                }
            }
        }

        // 4. Contextual 10-digit number starting with 0-5 when explicitly paired with contact keywords
        if (hasContactKeyword) {
            CONTEXTUAL_10_DIGIT_REGEX.find(dateStripped)?.let { match ->
                val digitsOnly = match.groupValues[1].filter { it.isDigit() }
                if (digitsOnly.length == 10) {
                    return buildBlockedResult(
                        score = 84,
                        reasonCode = "contextual_10digit_number",
                        humanReason = "Potential phone number shared with contact keywords.",
                        rawText = rawText,
                        redacted = redactPhoneMatches(normalized)
                    )
                }
            }
        }

        // 5. Lookalike / leetspeak digit obfuscation (e.g. "9876o5432l", "9876O 5432I")
        val leetCheck = detectLeetspeakPhone(dateStripped, hasContactKeyword)
        if (leetCheck != null) {
            return buildBlockedResult(
                score = leetCheck.first,
                reasonCode = "obfuscated_lookalike_number",
                humanReason = "Phone number disguised with lookalike characters detected.",
                rawText = rawText,
                redacted = leetCheck.second
            )
        }

        // 6. Word-encoded or mixed word+digit phone numbers (English & common Hinglish)
        val wordCheck = detectWordEncodedPhone(dateStripped, hasContactKeyword)
        if (wordCheck != null) {
            val (score, isMixed, redacted) = wordCheck
            if (score >= HIGH_CONFIDENCE_THRESHOLD) {
                return buildBlockedResult(
                    score = score,
                    reasonCode = if (isMixed) "mixed_words_and_digits" else "word_encoded_number",
                    humanReason = if (isMixed) {
                        "Phone number written with a mix of words and digits detected."
                    } else {
                        "Phone number written out in words detected."
                    },
                    rawText = rawText,
                    redacted = redacted
                )
            }
            if (score >= MEDIUM_CONFIDENCE_THRESHOLD) {
                return DetectionResult(
                    isBlocked = false,
                    confidence = ConfidenceLevel.MEDIUM,
                    confidenceScore = score,
                    reasonCode = if (isMixed) "mixed_words_and_digits" else "word_encoded_number",
                    humanReason = "Possible obfuscated contact number (below auto-block threshold).",
                    redactedPreview = redacted.take(500)
                )
            }
        }

        // 7. Split digits with letters/noise between short digit chunks (e.g. "9876a5432b10")
        val noisyDigits = extractNoisyDigitRun(dateStripped)
        if (noisyDigits != null && (hasContactKeyword || noisyDigits.startsWith("91") || noisyDigits[0] in '6'..'9')) {
            val core = stripLeadingCountryCode(noisyDigits)
            if (core.length == 10 && (core[0] in '6'..'9' || hasContactKeyword)) {
                val score = if (hasContactKeyword) 86 else 72
                if (score >= HIGH_CONFIDENCE_THRESHOLD) {
                    return buildBlockedResult(
                        score = score,
                        reasonCode = "obfuscated_separators",
                        humanReason = "Phone number split with characters/separators detected.",
                        rawText = rawText,
                        redacted = "[REDACTED PHONE]"
                    )
                }
            }
        }

        return DetectionResult(
            isBlocked = false,
            confidence = ConfidenceLevel.NONE,
            confidenceScore = 0,
            redactedPreview = ""
        )
    }

    /**
     * Normalizes Unicode full-width, Devanagari, Bengali, Gujarati, and Arabic-Indic
     * digits to ASCII 0-9, strips zero-width characters, and converts keycap digit emoji.
     */
    fun normalizeCharacters(input: String): String {
        val noZeroWidth = input.replace(ZERO_WIDTH_REGEX, "")
        val noKeycap = KEYCAP_COMBINING_REGEX.replace(noZeroWidth, "$1")
        val sb = StringBuilder(noKeycap.length)
        for (ch in noKeycap) {
            sb.append(mapUnicodeDigit(ch))
        }
        return sb.toString()
    }

    private fun mapUnicodeDigit(ch: Char): Char = when (ch) {
        in '\uFF10'..'\uFF19' -> ('0' + (ch - '\uFF10')) // Full-width
        in '\u0966'..'\u096F' -> ('0' + (ch - '\u0966')) // Devanagari
        in '\u09E6'..'\u09EF' -> ('0' + (ch - '\u09E6')) // Bengali
        in '\u0A66'..'\u0A6F' -> ('0' + (ch - '\u0A66')) // Gurmukhi
        in '\u0AE6'..'\u0AEF' -> ('0' + (ch - '\u0AE6')) // Gujarati
        in '\u0660'..'\u0669' -> ('0' + (ch - '\u0660')) // Arabic-Indic
        in '\u06F0'..'\u06F9' -> ('0' + (ch - '\u06F0')) // Extended Arabic-Indic
        in '\u0B66'..'\u0B6F' -> ('0' + (ch - '\u0B66')) // Oriya
        in '\u0BE6'..'\u0BEF' -> ('0' + (ch - '\u0BE6')) // Tamil
        in '\u0C66'..'\u0C6F' -> ('0' + (ch - '\u0C66')) // Telugu
        in '\u0CE6'..'\u0CEF' -> ('0' + (ch - '\u0CE6')) // Kannada
        in '\u0D66'..'\u0D6F' -> ('0' + (ch - '\u0D66')) // Malayalam
        else -> ch
    }

    private fun detectLeetspeakPhone(text: String, hasContactKeyword: Boolean): Pair<Int, String>? {
        val tokens = text.split(Regex("\\s+"))
        val digitStream = StringBuilder()
        var lookalikeCount = 0
        var realDigitCount = 0

        for (rawTok in tokens) {
            val cleaned = rawTok.trim { it in "()[]{}.,;:/\\|*_~\"'-" }
            if (cleaned.isEmpty()) continue
            val isNumericLike = cleaned.all { it in "0123456789oOlIi!-_./(),*" } &&
                cleaned.any { it.isDigit() }
            if (isNumericLike) {
                for (c in cleaned) {
                    when (c) {
                        in '0'..'9' -> {
                            digitStream.append(c)
                            realDigitCount++
                        }
                        'o', 'O' -> {
                            digitStream.append('0')
                            lookalikeCount++
                        }
                        'l', 'I', 'i', '!' -> {
                            digitStream.append('1')
                            lookalikeCount++
                        }
                    }
                }
            } else {
                val evaluated = evaluateLookalikeDigits(digitStream.toString(), realDigitCount, lookalikeCount, hasContactKeyword)
                if (evaluated != null) return evaluated
                digitStream.setLength(0)
                lookalikeCount = 0
                realDigitCount = 0
            }
        }
        return evaluateLookalikeDigits(digitStream.toString(), realDigitCount, lookalikeCount, hasContactKeyword)
    }

    private fun evaluateLookalikeDigits(
        rawDigits: String,
        realDigitCount: Int,
        lookalikeCount: Int,
        hasContactKeyword: Boolean
    ): Pair<Int, String>? {
        if (lookalikeCount == 0 || realDigitCount < 6) return null
        val core = stripLeadingCountryCode(rawDigits)
        if (core.length == 10 && core[0] in '6'..'9') {
            val score = if (hasContactKeyword) 92 else 85
            return score to "[REDACTED PHONE]"
        }
        return null
    }

    /**
     * Parses contiguous runs of number words, repeat multipliers ("double nine"),
     * and digits. Returns Triple(score, isMixedWordsAndDigits, redactedPreview).
     */
    private fun detectWordEncodedPhone(
        text: String,
        hasContactKeyword: Boolean
    ): Triple<Int, Boolean, String>? {
        // Tokenize keeping alphanumeric chunks
        val rawTokens = Regex("[A-Za-z0-9']+").findAll(text.lowercase(Locale.ROOT))
            .map { it.value to it.range }
            .toList()
        if (rawTokens.isEmpty()) return null

        var i = 0
        while (i < rawTokens.size) {
            var j = i
            var repeatMultiplier = 1
            var strongWordDigits = 0
            var weakWordDigits = 0
            var literalDigits = 0
            val accumulatedDigits = StringBuilder()
            var runStart = -1
            var runEnd = -1

            while (j < rawTokens.size) {
                val (tok, range) = rawTokens[j]
                when {
                    REPEAT_WORDS.containsKey(tok) -> {
                        repeatMultiplier = REPEAT_WORDS[tok] ?: 1
                        if (runStart == -1) runStart = range.first
                        runEnd = range.last
                        j++
                    }
                    STRONG_WORD_TO_DIGIT.containsKey(tok) -> {
                        val d = STRONG_WORD_TO_DIGIT[tok]!!
                        repeat(repeatMultiplier) {
                            accumulatedDigits.append(d)
                            strongWordDigits++
                        }
                        repeatMultiplier = 1
                        if (runStart == -1) runStart = range.first
                        runEnd = range.last
                        j++
                    }
                    WEAK_WORD_TO_DIGIT.containsKey(tok) && accumulatedDigits.isNotEmpty() -> {
                        val d = WEAK_WORD_TO_DIGIT[tok]!!
                        repeat(repeatMultiplier) {
                            accumulatedDigits.append(d)
                            weakWordDigits++
                        }
                        repeatMultiplier = 1
                        runEnd = range.last
                        j++
                    }
                    tok.all { it.isDigit() } -> {
                        if (repeatMultiplier > 1 && tok.length == 1) {
                            repeat(repeatMultiplier) {
                                accumulatedDigits.append(tok)
                                literalDigits++
                            }
                        } else {
                            accumulatedDigits.append(tok)
                            literalDigits += tok.length
                        }
                        repeatMultiplier = 1
                        if (runStart == -1) runStart = range.first
                        runEnd = range.last
                        j++
                    }
                    CONNECTOR_FILLERS.contains(tok) && accumulatedDigits.isNotEmpty() -> {
                        runEnd = range.last
                        j++
                    }
                    else -> break
                }
            }

            if (accumulatedDigits.length >= 10) {
                val digitsStr = accumulatedDigits.toString()
                val core = stripLeadingCountryCode(digitsStr)
                val validLength = core.length in 10..12
                val startsLikeIndian = core.isNotEmpty() && core[0] in '6'..'9'
                val hasStrongSignal = (strongWordDigits + literalDigits) >= 7
                val isMixed = literalDigits > 0 && (strongWordDigits + weakWordDigits) > 0

                if (validLength && (startsLikeIndian || hasContactKeyword) && hasStrongSignal) {
                    val baseScore = when {
                        core.length == 10 && startsLikeIndian && weakWordDigits <= 2 -> 90
                        core.length == 10 && startsLikeIndian -> 82
                        hasContactKeyword -> 82
                        else -> 65
                    }
                    val finalScore = if (hasContactKeyword) (baseScore + 5).coerceAtMost(96) else baseScore
                    val redacted = if (runStart in 0..text.lastIndex && runEnd in runStart..text.lastIndex) {
                        (text.substring(0, runStart) + "[REDACTED PHONE]" + text.substring(runEnd + 1)).trim()
                    } else {
                        "[REDACTED PHONE]"
                    }
                    return Triple(finalScore, isMixed, redacted.take(500))
                }
            }

            i = if (j > i) i + 1 else i + 1
        }
        return null
    }

    /**
     * Checks for short digit groups separated by single letters (e.g. "98x76y54z32w10").
     */
    private fun extractNoisyDigitRun(text: String): String? {
        val compact = text.replace(Regex("[\\s\\-_./\\\\,()|*:;•·~]+"), "")
        val match = Regex("""(?<!\d)(?:\+?91|0091|0)?([6-9](?:[a-zA-Z]{1,2}\d){5,9})(?!\d)""").find(compact)
            ?: return null
        val digits = match.groupValues[1].filter { it.isDigit() }
        return if (digits.length in 10..12) digits else null
    }

    private fun stripLeadingCountryCode(digits: String): String = when {
        digits.length == 14 && digits.startsWith("0091") -> digits.substring(4)
        digits.length == 12 && digits.startsWith("91") -> digits.substring(2)
        digits.length == 11 && digits.startsWith("0") -> digits.substring(1)
        else -> digits
    }

    private fun buildBlockedResult(
        score: Int,
        reasonCode: String,
        humanReason: String,
        rawText: String,
        redacted: String
    ): DetectionResult {
        val safePreview = redacted
            .ifBlank { "[REDACTED PHONE]" }
            .replace(Regex("""\b[6-9]\d{9}\b"""), "[REDACTED PHONE]")
            .take(500)
        return DetectionResult(
            isBlocked = true,
            confidence = ConfidenceLevel.HIGH,
            confidenceScore = score.coerceIn(0, 100),
            reasonCode = reasonCode,
            humanReason = humanReason,
            redactedPreview = safePreview
        )
    }

    fun redactPhoneMatches(text: String): String {
        return text
            .replace(PHONE_LINK_REGEX, "[REDACTED PHONE]")
            .replace(PREFIXED_INDIAN_MOBILE_REGEX, "[REDACTED PHONE]")
            .replace(PLAIN_OR_SEPARATED_INDIAN_MOBILE_REGEX, "[REDACTED PHONE]")
            .replace(CONTEXTUAL_10_DIGIT_REGEX) { m ->
                val digits = m.groupValues[1].filter { it.isDigit() }
                if (digits.length == 10) "[REDACTED PHONE]" else m.value
            }
            .take(500)
    }

    fun warningTextForViolation(violationCount: Int): String {
        return if (violationCount >= 2) {
            "$WARNING_BODY\n\n${String.format(Locale.US, REPEAT_VIOLATION_NOTICE, violationCount)}"
        } else {
            WARNING_BODY
        }
    }
}

/**
 * Thrown/returned inside Result.failure when a chat message is blocked by automated
 * contact-information protection before delivery.
 */
class ContactProtectionBlockedException(
    val detection: ContactProtectionDetector.DetectionResult,
    val violationCount: Int = 1,
    val reportId: String = ""
) : Exception(ContactProtectionDetector.warningTextForViolation(violationCount))
