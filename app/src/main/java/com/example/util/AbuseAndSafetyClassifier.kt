package com.example.util

import java.util.Locale

/**
 * Dating-friendly, context-aware on-device classifier for abusive language,
 * harassment, threats, blackmail, hate speech, and sexual coercion.
 *
 * Supports English, Hindi, Hinglish, Bengali (Unicode script), and Bengali written
 * in English letters (Banglish), plus common leetspeak/spelling variations.
 *
 * IMPORTANT DESIGN PRINCIPLE:
 * Romantic expressions, affection, compliments, consensual flirting, and normal
 * relationship conversations MUST NEVER be flagged as harmful.
 */
object AbuseAndSafetyClassifier {

    enum class Category(val wireValue: String) {
        NONE("none"),
        ABUSIVE_LANGUAGE("abusive_language"),
        HARASSMENT("harassment"),
        THREAT_OR_COERCION("threat_or_coercion"),
        HATE_SPEECH("hate_speech"),
        SEXUAL_HARASSMENT("sexual_harassment")
    }

    enum class Severity {
        NONE,
        LOW,
        MEDIUM,
        HIGH
    }

    data class Result(
        val isHarmful: Boolean,
        val shouldBlock: Boolean,
        val category: Category = Category.NONE,
        val severity: Severity = Severity.NONE,
        val confidenceScore: Int = 0,
        val reasonCode: String = "",
        val humanReason: String = "",
        val isQuotedOrReportedContext: Boolean = false
    )

    private val ZERO_WIDTH_REGEX = Regex("[\\u200B-\\u200F\\u202A-\\u202E\\u2060\\uFEFF\\u00AD]")

    // Signals that the user is quoting, reporting, or discussing bad language rather than attacking
    private val QUOTE_OR_REPORT_CONTEXT_REGEX = Regex(
        """(?i)\b(?:someone\s+(?:called|told|said|sent|messaged)|he\s+called\s+me|she\s+called\s+me|they\s+called\s+me|my\s+(?:friend|ex|boss|colleague)\s+(?:called|said|told)|reported\s+(?:him|her|them|someone)|why\s+do\s+people\s+say|don'?t\s+like\s+the\s+word|hate\s+when\s+people|keu\s+amake|kisi\s+ne\s+mujhe|কেউ\s+আমাকে)\b"""
    )

    // HIGH SEVERITY: Threats, violence, blackmail, sextortion, self-harm encouragement
    private val THREAT_PATTERNS = listOf(
        Regex("""(?i)\b(?:i\s*(?:will|'ll|am\s+going\s+to|gonna)\s*(?:kill|murder|hurt|beat|stab|shoot|rape|destroy|ruin|expose|leak|hack|find|stalk)\s*(?:you|ur|your|u))\b"""),
        Regex("""(?i)\b(?:kill\s+yourself|go\s+die|kys|die\s+you|hope\s+you\s+die|should\s+die)\b"""),
        Regex("""(?i)\b(?:leak|share|post|send|upload|viral)\s+(?:your|ur|teri|tumhari|tor|tomar)\s+(?:nudes?|photos?|pics?|videos?|private|chats?)\b"""),
        Regex("""(?i)\b(?:blackmail|extort|send\s+money\s+or\s+else|pay\s+me\s+or\s+else|i\s+know\s+where\s+you\s+live|i\s+have\s+your\s+(?:address|family|photos?|nudes?))\b"""),
        Regex("""(?i)\b(?:tujhe|tumhe|toke|tomake)\s+(?:maar|mar|khatam|barbad|shesh|dhore)\s*(?:dunga|dungi|dalunga|deb[eo]|felbo|korbo)\b"""),
        Regex("""(?i)(?:তোকে|তোমাকে)\s*(?:মেরে\s*ফেলব|শেষ\s*করে\s*দেব|ক্ষতি\s*করব|ধংস\s*করব|ভাইরাল\s*করে\s*দেব)"""),
        Regex("""(?i)(?:तुझे|तुम्हें)\s*(?:मार\s*दूंगा|मार\s*दूंगी|खत्म\s*कर\s*दूंगा|बर्बाद\s*कर\s*दूंगा|वायरल\s*कर\s*दूंगा)""")
    )

    // HIGH SEVERITY: Hate speech, violent slurs, discriminatory dehumanization
    private val HATE_SPEECH_PATTERNS = listOf(
        Regex("""(?i)\b(?:nigger|faggot|kike|chink|paki\s+scum|kill\s+all\s+\w+|death\s+to\s+\w+|go\s+back\s+to\s+your\s+country)\b"""),
        Regex("""(?i)\b(?:subhuman|vermin|cockroach)\s+(?:people|community|religion|caste)\b"""),
        Regex("""(?i)\b(?:chamar|bhangi|katua|mleccha)\b""")
    )

    // HIGH SEVERITY: Non-consensual sexual harassment / coercion
    private val SEXUAL_HARASSMENT_PATTERNS = listOf(
        Regex("""(?i)\b(?:send\s+(?:me\s+)?nudes?\s+or\s+else|show\s+(?:me\s+)?(?:your\s+)?(?:boobs|tits|pussy|dick|cock)\s+(?:right\s+now|or\s+else)|strip\s+for\s+me\s+or)\b"""),
        Regex("""(?i)\b(?:i\s*(?:will|'ll|wanna|want\s+to)\s+(?:rape|molest|force)\s+you)\b"""),
        Regex("""(?i)\b(?:send\s+(?:nudes|naked\s+pics?|dirty\s+pics?)|bhej\s+nude|nanga\s+photo\s+bhej|nude\s+patha)\b"""),
        Regex("""(?i)\b(?:slutt?y\s+whore|cheap\s+whore|randi\s+bhej|magi\s+koto\s+dam|rate\s+koto|how\s+much\s+for\s+(?:a\s+)?night|khankir\s+chele|khanki\s+magi)\b""")
    )

    // MEDIUM SEVERITY: Directed insults, vulgar profanity, personal attacks (EN / HI / Hinglish / BN / Banglish)
    private val ABUSIVE_INSULT_PATTERNS = listOf(
        // English directed profanity & insults
        Regex("""(?i)\b(?:fuck\s+(?:you|off|u)|f+\s*u+\s*c+\s*k+\s*(?:you|off|u)|motherfucker|mf|son\s+of\s+a\s+bitch|bitch|bastard|asshole|dickhead|dumbass|slut|whore|cunt|retard(?:ed)?|piece\s+of\s+shit|scumbag|loser|idiot|moron|stupid\s+(?:bitch|idiot|fool|girl|guy)|go\s+to\s+hell|shut\s+the\s+fuck\s+up|stfu)\b"""),
        // Hindi / Hinglish abusive words & personal attacks (avoid bare 'bc'/'mc' to prevent false positives like 'bc'=because)
        Regex("""(?i)\b(?:madarchod|bhenchod|behenchod|bhosdike|bhosdi|bsdk|chutiya|chutiye|chu+ti+ya|gandu|gaandu|harami|haramzada|haramzadi|kamina|kamine|kaminey|kutta|kutte|kutti|kuttiya|suar|suwar|randi|raand|chinal|bhadwa|bhadwe|laude|lode|lund|lavde|jhatu|ullu\s+ka\s+pattha|bakwas\s+band\s+kar|aukat\s+mein\s+reh)\b"""),
        // Banglish (Bengali written in English letters) abusive words
        Regex("""(?i)\b(?:bokachoda|boka\s*choda|khanki|khankir\s*chele|magi|magir\s*chele|chudir\s*bhai|chod|choda|bal\s*chal|haramjada|kutta\s*kothakar|shuar|shuarer\s*bacha|gadha|gadhakothakar|pagol\s*choda|beshya|laora|leora|bara\s*khai|chup\s+kor\s+harami)\b"""),
        // Bengali Unicode script abusive words
        Regex("""(?:বোকাচোদা|খানকি|খানকির\s*ছেলে|মাগী|মাগি|চুদির\s*ভাই|চুদা|হারামজাদা|হারামজাদী|শুয়োরের\s*বাচ্চা|কুত্তার\s*বাচ্চা|বেশ্যা|বালছাল|ল্যাওড়া)"""),
        // Hindi Devanagari script abusive words
        Regex("""(?:मादरचोद|बहनचोद|भोसड़ीके|चूतिया|गांडू|हरामी|हरामजादा|कमीना|कमीनी|रंडी|भड़वा|लौड़े|झांटू)""")
    )

    // MEDIUM SEVERITY: Harassment, bullying, repeated unwanted pressure, humiliation
    private val HARASSMENT_PATTERNS = listOf(
        Regex("""(?i)\b(?:you(?:'re|\s+are)\s+(?:so\s+)?(?:ugly|fat|disgusting|pathetic|worthless|trash|garbage|stupid|dumb|crazy|psycho|loser|creep|shameless|characterless))\b"""),
        Regex("""(?i)\b(?:nobody\s+(?:likes|loves|wants)\s+you|you\s+deserve\s+nothing|you\s+make\s+me\s+sick|get\s+lost\s+forever|shut\s+up\s+stupid|stay\s+away\s+idiot)\b"""),
        Regex("""(?i)\b(?:tu\s+(?:ganda|gandi|pagal|bewakoof|ghatiya|bekar|nich|gawar)\s+hai|tui\s+(?:kharap|baje|boka|joghonno|nich)\b)"""),
        Regex("""(?:তুই\s*(?:জঘন্য|নোংরা|বোকা|খারাপ|ফালতু|পাগল)|তোমাকে\s*কেউ\s*ভালোবাসে\s*না)""")
    )

    // LOW SEVERITY: Mildly rude / ambiguous expressions (never auto-blocked)
    private val MILD_AMBIGUOUS_PATTERNS = listOf(
        Regex("""(?i)\b(?:annoying|weirdo|nonsense|rubbish|shut\s+up|whatever\s+man|go\s+away|stupid)\b""")
    )

    // Explicit dating-friendly / affectionate whitelist signal (lowers false-positive chance on mild words)
    private val AFFECTIONATE_CONTEXT_REGEX = Regex(
        """(?i)\b(?:i\s+love\s+you|love\s+you|i\s+like\s+you|i\s+miss\s+you|miss\s+you|you(?:'re|\s+are)\s+(?:amazing|beautiful|gorgeous|handsome|cute|sweet|kind|wonderful|special)|bhalobashi|bhalobasi|tomake\s+bhalobashi|tomake\s+posondo|pyaar|pyar|pasand|mohabbat|ishq|dil\s+se|jaanu|jaan|sweetheart|darling|handsome|beautiful|cutie|flirt|date|coffee|romantic|respect)\b|(?:ভালোবাসি|ভালবাসি|পছন্দ|মিষ্টি|সুন্দর|মিস\s*করছি|ভালো\s*লাগে|प्यार|पसंद|खूबसूरत|अच्छा\s*लगता)"""
    )

    /**
     * Evaluates a message for harmful, abusive, threatening, or harassing content.
     * Preserves romantic, affectionate, and respectful dating conversations.
     */
    fun analyze(rawText: String): Result {
        if (rawText.isBlank()) return Result(isHarmful = false, shouldBlock = false)

        val cleaned = rawText.replace(ZERO_WIDTH_REGEX, "").trim()
        val deLeeted = normalizeMildLeetspeak(cleaned)
        val isQuoted = QUOTE_OR_REPORT_CONTEXT_REGEX.containsMatchIn(cleaned)
        val isAffectionate = AFFECTIONATE_CONTEXT_REGEX.containsMatchIn(cleaned)

        // 1. Threats / Blackmail / Coercion / Self-harm (always HIGH unless clearly quoted)
        for (pattern in THREAT_PATTERNS) {
            if (pattern.containsMatchIn(cleaned) || pattern.containsMatchIn(deLeeted)) {
                return if (isQuoted) {
                    Result(
                        isHarmful = true,
                        shouldBlock = false,
                        category = Category.THREAT_OR_COERCION,
                        severity = Severity.LOW,
                        confidenceScore = 50,
                        reasonCode = "quoted_threat_discussion",
                        humanReason = "Possible quoted or reported threat language (not blocked).",
                        isQuotedOrReportedContext = true
                    )
                } else {
                    Result(
                        isHarmful = true,
                        shouldBlock = true,
                        category = Category.THREAT_OR_COERCION,
                        severity = Severity.HIGH,
                        confidenceScore = 96,
                        reasonCode = "threat_or_coercion",
                        humanReason = "Threat, intimidation, blackmail, or coercive language detected."
                    )
                }
            }
        }

        // 2. Hate speech & severe discriminatory slurs
        for (pattern in HATE_SPEECH_PATTERNS) {
            if (pattern.containsMatchIn(cleaned) || pattern.containsMatchIn(deLeeted)) {
                return Result(
                    isHarmful = true,
                    shouldBlock = !isQuoted,
                    category = Category.HATE_SPEECH,
                    severity = if (isQuoted) Severity.LOW else Severity.HIGH,
                    confidenceScore = if (isQuoted) 50 else 95,
                    reasonCode = if (isQuoted) "quoted_hate_speech" else "hate_speech",
                    humanReason = if (isQuoted) {
                        "Possible quoted discriminatory language (not blocked)."
                    } else {
                        "Hate speech or discriminatory slur detected."
                    },
                    isQuotedOrReportedContext = isQuoted
                )
            }
        }

        // 3. Sexual harassment / non-consensual explicit coercion
        for (pattern in SEXUAL_HARASSMENT_PATTERNS) {
            if (pattern.containsMatchIn(cleaned) || pattern.containsMatchIn(deLeeted)) {
                return Result(
                    isHarmful = true,
                    shouldBlock = !isQuoted,
                    category = Category.SEXUAL_HARASSMENT,
                    severity = if (isQuoted) Severity.LOW else Severity.HIGH,
                    confidenceScore = if (isQuoted) 52 else 93,
                    reasonCode = if (isQuoted) "quoted_sexual_harassment" else "sexual_harassment",
                    humanReason = if (isQuoted) {
                        "Possible quoted sexual harassment reference (not blocked)."
                    } else {
                        "Sexually harassing, explicit solicitation, or non-consensual language detected."
                    },
                    isQuotedOrReportedContext = isQuoted
                )
            }
        }

        // 4. Directed insults & vulgar profanity (English / Hindi / Hinglish / Bengali / Banglish)
        for (pattern in ABUSIVE_INSULT_PATTERNS) {
            if (pattern.containsMatchIn(cleaned) || pattern.containsMatchIn(deLeeted)) {
                return Result(
                    isHarmful = true,
                    shouldBlock = !isQuoted,
                    category = Category.ABUSIVE_LANGUAGE,
                    severity = if (isQuoted) Severity.LOW else Severity.MEDIUM,
                    confidenceScore = if (isQuoted) 48 else 90,
                    reasonCode = if (isQuoted) "quoted_abusive_language" else "abusive_language",
                    humanReason = if (isQuoted) {
                        "Quoted or reported abusive language (allowed for reporting/discussion)."
                    } else {
                        "Abusive language, profanity, or personal insult detected."
                    },
                    isQuotedOrReportedContext = isQuoted
                )
            }
        }

        // 5. Harassment / bullying / humiliation
        for (pattern in HARASSMENT_PATTERNS) {
            if (pattern.containsMatchIn(cleaned) || pattern.containsMatchIn(deLeeted)) {
                return Result(
                    isHarmful = true,
                    shouldBlock = !isQuoted,
                    category = Category.HARASSMENT,
                    severity = if (isQuoted) Severity.LOW else Severity.MEDIUM,
                    confidenceScore = if (isQuoted) 48 else 86,
                    reasonCode = if (isQuoted) "quoted_harassment" else "harassment_bullying",
                    humanReason = if (isQuoted) {
                        "Quoted or reported harassment language (not blocked)."
                    } else {
                        "Harassment, bullying, or humiliating personal attack detected."
                    },
                    isQuotedOrReportedContext = isQuoted
                )
            }
        }

        // 6. Mild/ambiguous phrasing — NEVER block affectionate messages or casual banter
        if (!isAffectionate && !isQuoted) {
            for (pattern in MILD_AMBIGUOUS_PATTERNS) {
                if (pattern.containsMatchIn(cleaned)) {
                    return Result(
                        isHarmful = false,
                        shouldBlock = false,
                        category = Category.ABUSIVE_LANGUAGE,
                        severity = Severity.LOW,
                        confidenceScore = 40,
                        reasonCode = "mild_ambiguous_language",
                        humanReason = "Ambiguous mild phrasing (allowed without blocking)."
                    )
                }
            }
        }

        return Result(isHarmful = false, shouldBlock = false)
    }

    /**
     * Normalizes common symbol/digit leetspeak substitutions inside words
     * (e.g., "f@ck", "b!tch", "sh1t", "ch*tiya", "b0kachoda") without mutating
     * normal romantic text or Unicode Bengali/Hindi scripts.
     */
    private fun normalizeMildLeetspeak(input: String): String {
        val sb = StringBuilder(input.length)
        for (i in input.indices) {
            val c = input[i]
            val prevLetter = i > 0 && input[i - 1].isLetter()
            val nextLetter = i + 1 < input.length && input[i + 1].isLetter()
            val mapped = when {
                c == '@' && prevLetter && nextLetter -> 'a'
                c == '!' && prevLetter && nextLetter -> 'i'
                c == '1' && prevLetter && nextLetter -> 'i'
                c == '0' && prevLetter && nextLetter -> 'o'
                c == '3' && prevLetter && nextLetter -> 'e'
                c == '5' && prevLetter && nextLetter -> 's'
                c == '$' && prevLetter && nextLetter -> 's'
                c == '*' && prevLetter && nextLetter -> 'u'
                else -> c
            }
            sb.append(mapped)
        }
        return sb.toString()
    }
}
