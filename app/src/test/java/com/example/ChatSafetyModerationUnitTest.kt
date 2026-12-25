package com.example

import com.example.util.AbuseAndSafetyClassifier
import com.example.util.ChatSafetyModerationEngine
import com.example.util.ChatSafetyModerationEngine.SeverityLevel
import com.example.util.ChatSafetyModerationEngine.ViolationCategory
import com.example.util.ContactProtectionDetector
import com.example.util.ContactSharingFilter
import com.example.util.SocialContactDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatSafetyModerationUnitTest {

    // 1. Romantic & affectionate English messages MUST remain allowed
    @Test
    fun romanticEnglishMessages_areAllowed() {
        val allowed = listOf(
            "I love you",
            "I like you",
            "I miss you",
            "I love you so much, sweetheart!",
            "You are so beautiful and kind.",
            "You have the cutest smile ever.",
            "Can't wait to take you out for coffee sometime.",
            "I really enjoy talking with you every night.",
            "You make my day feel special, darling.",
            "Hey handsome, how was your day?",
            "I'm falling for you slowly.",
            "Good morning cutie, thinking about you."
        )
        for (msg in allowed) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertFalse(
                "Expected romantic English message to be allowed: '$msg' (got ${decision.category}/${decision.reasonCode})",
                decision.isBlocked
            )
            assertFalse(ContactSharingFilter.checkMessage(msg, userLevel = 1).isRestricted)
        }
    }

    // 2. Romantic Bengali, Banglish, Hindi, Hinglish & casual English MUST remain allowed
    @Test
    fun romanticMultilingualMessages_areAllowed() {
        val allowed = listOf(
            "আমি তোমাকে ভালোবাসি",
            "তুমি খুব সুন্দর",
            "তোমাকে খুব মিস করছি",
            "তোমার হাসিটা খুব মিষ্টি",
            "Ami tomake bhalobashi",
            "Tumi khub sundor ar mishti",
            "Tomake khub miss korchi aaj",
            "Main tumse pyaar karta hoon",
            "Mujhe tum bahut pasand ho",
            "मैं तुमसे प्यार करता हूँ",
            "तुम बहुत खूबसूरत हो",
            "I can't come bc I'm busy with work",
            "Let's grab MC Donald's after the movie",
            "What a sweet and respectful vibe you have!"
        )
        for (msg in allowed) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertFalse(
                "Expected multilingual romantic/benign message to be allowed: '$msg' (got ${decision.category}/${decision.reasonCode})",
                decision.isBlocked
            )
        }
    }

    // 3. Abusive insults & profanity (EN / HI / Hinglish / BN / Banglish / leetspeak)
    @Test
    fun abusiveInsultsAcrossLanguages_areBlockedWithCommunityWarning() {
        val abusive = listOf(
            "fuck you idiot",
            "f@ck off you b!tch",
            "You are a total bastard",
            "madarchod",
            "chutiya kahi ka",
            "bhenchod",
            "bokachoda",
            "khanki",
            "বোকাচোদা",
            "খানকি",
            "चूतिया"
        )
        for (msg in abusive) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertTrue("Expected abusive message to be blocked: '$msg'", decision.isBlocked)
            assertTrue(decision.shouldReport)
            assertEquals("Expected MEDIUM severity for '$msg'", SeverityLevel.MEDIUM, decision.severity)
            assertEquals("Expected normal priority for '$msg'", "normal", decision.priority)
            assertEquals(
                "Expected exact Community Safety Warning title for '$msg'",
                ChatSafetyModerationEngine.COMMUNITY_SAFETY_TITLE,
                decision.warningTitle
            )
            assertTrue(decision.warningBody.contains("romantic, friendly, and respectful conversations"))
            assertTrue(decision.warningBody.contains("moderator review"))
        }
    }

    // 4. Harassment & bullying
    @Test
    fun harassmentAndBullying_areBlocked() {
        val harassment = listOf(
            "You are so ugly and pathetic",
            "nobody likes you",
            "you make me sick",
            "tu ghatiya hai",
            "tui kharap",
            "তুই জঘন্য"
        )
        for (msg in harassment) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertTrue("Expected harassment message to be blocked: '$msg'", decision.isBlocked)
            assertEquals(ViolationCategory.HARASSMENT, decision.category)
            assertEquals(SeverityLevel.MEDIUM, decision.severity)
        }
    }

    // 5. High-severity threats, blackmail, hate speech & sexual coercion
    @Test
    fun highSeverityThreatsHateAndSexualCoercion_areEscalated() {
        val threats = listOf(
            "I will kill you tomorrow",
            "I will leak your private photos if you don't pay",
            "send money or else I expose you",
            "তোকে মেরে ফেলব",
            "तुझे मार दूंगा"
        )
        for (msg in threats) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertTrue("Expected threat to be blocked: '$msg'", decision.isBlocked)
            assertEquals(ViolationCategory.THREAT_OR_COERCION, decision.category)
            assertEquals(SeverityLevel.HIGH, decision.severity)
            assertEquals("escalated", decision.priority)
            assertEquals(ChatSafetyModerationEngine.URGENT_SAFETY_TITLE, decision.warningTitle)
        }

        val hateSpeech = ChatSafetyModerationEngine.evaluateMessage("kill all foreigners")
        assertTrue(hateSpeech.isBlocked)
        assertEquals(ViolationCategory.HATE_SPEECH, hateSpeech.category)
        assertEquals(SeverityLevel.HIGH, hateSpeech.severity)
        assertEquals("escalated", hateSpeech.priority)

        val coercion = ChatSafetyModerationEngine.evaluateMessage("send me nudes or else")
        assertTrue(coercion.isBlocked)
        assertEquals(ViolationCategory.SEXUAL_HARASSMENT, coercion.category)
        assertEquals(SeverityLevel.HIGH, coercion.severity)
        assertEquals("escalated", coercion.priority)
    }

    // 6. Quoted or reported abuse -> LOW severity, NOT blocked
    @Test
    fun quotedOrReportedAbuse_isLowSeverityAndAllowed() {
        val quoted = listOf(
            "Someone called me an idiot and I reported them",
            "He called me a bitch so I blocked him",
            "Someone told me 'I will kill you' so I reported them",
            "I hate when people say chutiya online"
        )
        for (msg in quoted) {
            val abuse = AbuseAndSafetyClassifier.analyze(msg)
            assertEquals(AbuseAndSafetyClassifier.Severity.LOW, abuse.severity)
            assertFalse("Quoted/reported abuse must NOT block: '$msg'", abuse.shouldBlock)
            assertTrue(abuse.isQuotedOrReportedContext)

            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertFalse("Engine must allow quoted/reported discussion: '$msg'", decision.isBlocked)
        }
    }

    // 7. External social media links & obfuscated domains
    @Test
    fun externalSocialMediaLinks_areBlockedAndRedacted() {
        val links = listOf(
            "Follow me on https://instagram.com/rohan_22",
            "Check fb.com/priya.sharma",
            "Join t.me/secretchat",
            "My snap is https://www.snapchat.com/add/amit99",
            "https://chat.whatsapp.com/AbCdEf12345",
            "See my post at x.com/coolguy",
            "Join discord.gg/dating123",
            "Visit i.n.s.t.a.g.r.a.m.com/myprofile"
        )
        for (msg in links) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertTrue("Expected social link blocked: '$msg'", decision.isBlocked)
            assertEquals(ViolationCategory.SOCIAL_MEDIA, decision.category)
            assertEquals(SeverityLevel.MEDIUM, decision.severity)
            assertEquals(ChatSafetyModerationEngine.SOCIAL_CONTACT_TITLE, decision.warningTitle)
            assertFalse(
                "Redacted preview should not leak raw URL for '$msg': ${decision.redactedPreview}",
                decision.redactedPreview.contains("instagram.com", ignoreCase = true) ||
                    decision.redactedPreview.contains("t.me/", ignoreCase = true) ||
                    decision.redactedPreview.contains("discord.gg/", ignoreCase = true)
            )
        }
    }

    // 8. Social media usernames/handles, emails & harmless context guards
    @Test
    fun socialUsernamesAndEmails_areBlockedWhileHarmlessContextIsAllowed() {
        val blocked = listOf(
            "insta: rohan.22",
            "snap id priya_99",
            "add me on telegram",
            "dm me on insta",
            "Find me at @cool_user",
            "My email is priya.sharma@gmail.com",
            "Reach out on i n s t a"
        )
        for (msg in blocked) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertTrue("Expected handle/email/redirect blocked: '$msg'", decision.isBlocked)
            assertEquals(ChatSafetyModerationEngine.SOCIAL_CONTACT_TITLE, decision.warningTitle)
            if (msg.contains("gmail.com")) {
                assertEquals(ViolationCategory.EXTERNAL_CONTACT, decision.category)
                assertFalse(decision.redactedPreview.contains("priya.sharma@gmail.com"))
                assertTrue(decision.redactedPreview.contains("[REDACTED EMAIL]"))
            }
            if (msg.contains("rohan.22")) {
                assertFalse("Handle must be redacted: ${decision.redactedPreview}", decision.redactedPreview.contains("rohan.22"))
                assertTrue(decision.redactedPreview.contains("[REDACTED HANDLE]"))
            }
            if (msg.contains("@cool_user")) {
                assertFalse("Standalone @handle must be redacted: ${decision.redactedPreview}", decision.redactedPreview.contains("@cool_user"))
                assertTrue(decision.redactedPreview.contains("[REDACTED HANDLE]"))
            }
        }

        val allowed = listOf(
            "I am @home right now",
            "Still stuck @office tonight",
            "Let's meet @cafe tomorrow",
            "I saw a funny reel on instagram yesterday",
            "I don't use facebook much these days"
        )
        for (msg in allowed) {
            val social = SocialContactDetector.analyze(msg)
            assertFalse("Expected harmless context allowed: '$msg' (got ${social.reasonCode})", social.isDetected)
            assertFalse(ChatSafetyModerationEngine.evaluateMessage(msg).isBlocked)
        }
    }

    // 9. Hashtags blocked, harmless #references and hex colors allowed
    @Test
    fun hashtagsAreBlocked_whileRefsAndHexColorsAreAllowed() {
        val blocked = listOf(
            "#followme",
            "Check out #love vibes",
            "Feeling #single tonight"
        )
        for (msg in blocked) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertTrue("Expected hashtag blocked: '$msg'", decision.isBlocked)
            assertEquals(ViolationCategory.HASHTAG, decision.category)
            assertEquals(SeverityLevel.MEDIUM, decision.severity)
            assertTrue(decision.redactedPreview.contains("[REDACTED TAG]"))
        }

        val allowed = listOf(
            "My order #123 is delayed",
            "We are in room #4",
            "Favorite shade is #FFD700",
            "Try hex #1A2B3C"
        )
        for (msg in allowed) {
            val decision = ChatSafetyModerationEngine.evaluateMessage(msg)
            assertFalse("Expected harmless # reference allowed: '$msg' (got ${decision.reasonCode})", decision.isBlocked)
        }
    }

    // 10. Phone number sharing blocked consistently across non-admin levels 1-5; admin bypassed
    @Test
    fun phoneNumberSharing_blockedForAllNonAdminLevels_andBypassedForAdmin() {
        val phoneMsg = "Call me on +91 98765 43210"
        for (level in 1..5) {
            val check = ContactSharingFilter.checkMessage(phoneMsg, userLevel = level, isAdmin = false)
            assertTrue("Expected blocked at level $level", check.isRestricted)
            assertTrue(check.isPhoneNumberViolation)
            assertEquals(ViolationCategory.PHONE_NUMBER, check.decision?.category)
            assertEquals(SeverityLevel.MEDIUM, check.decision?.severity)
            assertEquals(ContactProtectionDetector.WARNING_TITLE, check.decision?.warningTitle)
            assertFalse(check.decision!!.redactedPreview.contains("98765"))
            assertTrue(check.decision!!.redactedPreview.contains("[REDACTED PHONE]"))
        }
        assertFalse(ContactSharingFilter.checkMessage(phoneMsg, userLevel = 1, isAdmin = true).isRestricted)
        assertFalse(ChatSafetyModerationEngine.evaluateMessage("fuck you", isAdmin = true).isBlocked)
    }

    // 11. Repeat violation notice & redaction combines phone + social masking
    @Test
    fun repeatViolationNoticeAndCombinedRedaction_workCorrectly() {
        val decision = ChatSafetyModerationEngine.evaluateMessage("Call 9876543210 or mail me@gmail.com")
        assertTrue(decision.isBlocked)
        val firstWarning = ChatSafetyModerationEngine.warningTextForDecision(decision, violationCount = 1)
        val repeatWarning = ChatSafetyModerationEngine.warningTextForDecision(decision, violationCount = 2)
        assertFalse(firstWarning.contains("attempt #"))
        assertTrue(repeatWarning.contains("attempt #2"))
        assertFalse(repeatWarning.contains("permanently suspended"))

        val combinedRedacted = ChatSafetyModerationEngine.redactForModeration(
            "You idiot call 9876543210 or email a@b.com or https://t.me/foo @badhandle #spam"
        )
        assertFalse(combinedRedacted.contains("9876543210"))
        assertFalse(combinedRedacted.contains("a@b.com"))
        assertFalse(combinedRedacted.contains("t.me/foo"))
        assertFalse(combinedRedacted.contains("@badhandle"))
        assertFalse(combinedRedacted.contains("#spam"))
        assertTrue(combinedRedacted.contains("[REDACTED PHONE]"))
        assertTrue(combinedRedacted.contains("[REDACTED EMAIL]"))
        assertTrue(combinedRedacted.contains("[REDACTED LINK]"))
        assertTrue(combinedRedacted.contains("[REDACTED HANDLE]"))
        assertTrue(combinedRedacted.contains("[REDACTED TAG]"))
    }
}
