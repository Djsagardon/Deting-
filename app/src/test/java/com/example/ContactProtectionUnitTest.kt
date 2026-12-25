package com.example

import com.example.util.ContactProtectionDetector
import com.example.util.ContactSharingFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactProtectionUnitTest {

    @Test
    fun normalMessages_areAllowed() {
        val benignMessages = listOf(
            "Hey! How are you doing today?",
            "Nice to match with you!",
            "Let's meet for coffee at 5:30 PM tomorrow.",
            "My birthday is 25/12/2026.",
            "I was born on 1998-05-14.",
            "That movie ticket costs Rs. 350.",
            "The restaurant bill was ₹1,250.",
            "I live in Sector 14, Gurgaon.",
            "One day I want to go to Goa for two weeks.",
            "I have zero complaints about the weather today.",
            "No worries, talk to you later!",
            "This place is 4 km from the metro station.",
            "My lucky numbers are 7, 14, and 21."
        )
        for (msg in benignMessages) {
            val result = ContactProtectionDetector.analyze(msg)
            assertFalse("Expected benign message to be allowed: '$msg' (got ${result.reasonCode}, score=${result.confidenceScore})", result.isBlocked)
        }
    }

    @Test
    fun standardIndianMobileNumbers_areBlockedAndRedacted() {
        val cases = listOf(
            "9876543210",
            "Call me at 8123456789",
            "7012345678 is my number",
            "Reach me on 6987654321 tonight"
        )
        for (msg in cases) {
            val result = ContactProtectionDetector.analyze(msg)
            assertTrue("Expected blocked: '$msg'", result.isBlocked)
            assertEquals(ContactProtectionDetector.ConfidenceLevel.HIGH, result.confidence)
            assertTrue(result.confidenceScore >= ContactProtectionDetector.HIGH_CONFIDENCE_THRESHOLD)
            assertFalse("Redacted preview must not leak raw digits: ${result.redactedPreview}", result.redactedPreview.contains(Regex("\\d{10}")))
            assertTrue(result.redactedPreview.contains("[REDACTED PHONE]"))
        }
    }

    @Test
    fun countryCodeAndFormattedVariations_areBlocked() {
        val cases = listOf(
            "+919876543210",
            "+91 98765 43210",
            "+91-98765-43210",
            "0091 9876543210",
            "91 98765 43210",
            "09876543210",
            "98765 43210",
            "98765-43210",
            "98765.43210",
            "(987) 654-3210",
            "987_654_3210",
            "9-8-7-6-5-4-3-2-1-0",
            "9 8 7 6 5 4 3 2 1 0",
            "98765\n43210",
            "987/654/3210",
            "98765•43210"
        )
        for (msg in cases) {
            val result = ContactProtectionDetector.analyze(msg)
            assertTrue("Expected formatted phone to be blocked: '$msg'", result.isBlocked)
            assertTrue(result.confidenceScore >= ContactProtectionDetector.HIGH_CONFIDENCE_THRESHOLD)
        }
    }

    @Test
    fun disguisedUnicodeEmojiAndZeroWidthNumbers_areBlocked() {
        val cases = listOf(
            "9\u200B8\u200C7\u200D6543210",           // zero-width characters
            "9️⃣8️⃣7️⃣6️⃣5️⃣4️⃣3️⃣2️⃣1️⃣0️⃣",          // keycap digit emoji
            "９８７６５４３２１０",                       // full-width digits
            "९८७६५४३२१०",                               // Devanagari digits
            "৯৮৭৬৫৪৩২১০",                               // Bengali digits
            "૯૮૭૬૫૪૩૨૧૦",                               // Gujarati digits
            "9876o5432l",                               // leetspeak o/l
            "call me 9876O 5432I"                       // leetspeak O/I with keyword
        )
        for (msg in cases) {
            val result = ContactProtectionDetector.analyze(msg)
            assertTrue("Expected obfuscated phone to be blocked: '$msg'", result.isBlocked)
        }
    }

    @Test
    fun wordEncodedAndMixedNumbers_areBlocked() {
        val cases = listOf(
            "nine eight seven six five four three two one zero",
            "call me at nine eight seven six five four three two one zero",
            "double nine eight seven six five four three two one",
            "98 seven six 54 three two 10",
            "my number is nau aath saat chhah paanch char teen do ek shunya",
            "nine dash eight dash seven dash six dash five dash four dash three dash two dash one dash zero"
        )
        for (msg in cases) {
            val result = ContactProtectionDetector.analyze(msg)
            assertTrue("Expected word-encoded phone to be blocked: '$msg' (score=${result.confidenceScore})", result.isBlocked)
        }
    }

    @Test
    fun whatsappAndTelPhoneLinks_areBlocked() {
        val cases = listOf(
            "https://wa.me/919876543210",
            "wa.me/+919876543210",
            "tel:9876543210",
            "https://api.whatsapp.com/send?phone=919876543210"
        )
        for (msg in cases) {
            val result = ContactProtectionDetector.analyze(msg)
            assertTrue("Expected phone link to be blocked: '$msg'", result.isBlocked)
            assertEquals("whatsapp_phone_link", result.reasonCode)
        }
    }

    @Test
    fun nonPhoneTenDigitNumberWithoutKeyword_isNotOverBlocked() {
        val result = ContactProtectionDetector.analyze("Order ref 1234567890 arrived")
        assertFalse("10-digit ID starting with 1 without contact keyword should not be blocked", result.isBlocked)

        val withKeyword = ContactProtectionDetector.analyze("Call my office number 1234567890")
        assertTrue("10-digit number paired with explicit contact keywords should be blocked", withKeyword.isBlocked)
    }

    @Test
    fun contactSharingFilter_blocksPhoneForAllRegularLevelsAndAllowsAdmins() {
        val phoneMsg = "Text me at +91 98765 43210"
        for (level in 1..5) {
            val res = ContactSharingFilter.checkMessage(phoneMsg, userLevel = level, isAdmin = false)
            assertTrue("Phone must be blocked at level $level", res.isRestricted)
            assertTrue(res.isPhoneNumberViolation)
        }
        val adminRes = ContactSharingFilter.checkMessage(phoneMsg, userLevel = 5, isAdmin = true)
        assertFalse("Admin bypass must remain intact", adminRes.isRestricted)
    }

    @Test
    fun warningCopy_matchesRequiredTextAndEscalatesOnRepeatWithoutAutoBan() {
        val firstWarning = ContactProtectionDetector.warningTextForViolation(1)
        assertTrue(firstWarning.contains("Your message contains a phone number or personal contact information."))
        assertTrue(firstWarning.contains("This message was not delivered and has been submitted for moderator review."))
        assertTrue(firstWarning.contains("Please do not share phone numbers or personal contact information on Mini Match."))
        assertFalse(firstWarning.contains("attempt #"))

        val repeatWarning = ContactProtectionDetector.warningTextForViolation(3)
        assertTrue(repeatWarning.contains("attempt #3"))
        assertTrue(repeatWarning.contains("temporary chat restrictions after moderator review"))
        assertFalse(repeatWarning.contains("permanently suspended"))
    }
}
