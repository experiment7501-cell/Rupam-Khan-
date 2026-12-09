package com.jarvis.assistant.autopilot

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure JVM unit tests for JARVIS Call Filter & VIP Exclude evaluation,
 * multilingual outbound call command parsing, and pre-call phone/language normalization.
 */
class JarvisCallFilterAndCommandParserTest {

    // =========================================================================
    // 1. Auto-Answer Filter Rules & VIP Exclude List Evaluation
    // =========================================================================

    @Test
    fun `evaluateAutoAnswerFilterRule allows all calls under all rule`() {
        val allowedUnknown = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "all",
            phoneNumber = "+919876543210",
            contactName = "Unknown Caller",
            isKnownSavedContact = false,
            vipExcludedList = setOf("Mom", "+919876543210")
        )
        assertTrue(allowedUnknown)

        val allowedContact = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "ALL",
            phoneNumber = "+919830112233",
            contactName = "Rahul Sharma",
            isKnownSavedContact = true,
            vipExcludedList = emptySet()
        )
        assertTrue(allowedContact)
    }

    @Test
    fun `evaluateAutoAnswerFilterRule enforces unknown_only and contacts_only rules`() {
        val unknownRuleWithSaved = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "unknown_only",
            phoneNumber = "+919830112233",
            contactName = "Rahul Sharma",
            isKnownSavedContact = true,
            vipExcludedList = emptySet()
        )
        assertFalse(unknownRuleWithSaved)

        val unknownRuleWithUnknown = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "unknown_only",
            phoneNumber = "+919830998877",
            contactName = "",
            isKnownSavedContact = false,
            vipExcludedList = emptySet()
        )
        assertTrue(unknownRuleWithUnknown)

        val contactsRuleWithUnknown = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "contacts_only",
            phoneNumber = "+919830998877",
            contactName = "",
            isKnownSavedContact = false,
            vipExcludedList = emptySet()
        )
        assertFalse(contactsRuleWithUnknown)

        val contactsRuleWithSaved = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "contacts_only",
            phoneNumber = "+919830112233",
            contactName = "Rahul Sharma",
            isKnownSavedContact = true,
            vipExcludedList = emptySet()
        )
        assertTrue(contactsRuleWithSaved)
    }

    @Test
    fun `evaluateAutoAnswerFilterRule blocks VIP numbers and contact names in vip_exclude mode`() {
        val vipList = listOf("Mom", "+91 98301 23456", "Boss Office")

        // Match by normalized last-10-digits even when incoming format uses 0 prefix
        val blockedByDigits = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "vip_exclude",
            phoneNumber = "09830123456",
            contactName = "Unknown",
            isKnownSavedContact = false,
            vipExcludedList = vipList
        )
        assertFalse(blockedByDigits)

        // Match by case-insensitive display name
        val blockedByName = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "vip_exclude",
            phoneNumber = "+919000011111",
            contactName = "mom",
            isKnownSavedContact = true,
            vipExcludedList = vipList
        )
        assertFalse(blockedByName)

        // Non-VIP caller is allowed
        val allowedNonVip = JarvisCallManager.evaluateAutoAnswerFilterRule(
            filterModeRaw = "vip_exclude",
            phoneNumber = "+919123456789",
            contactName = "Delivery Courier",
            isKnownSavedContact = false,
            vipExcludedList = vipList
        )
        assertTrue(allowedNonVip)
    }

    @Test
    fun `isCallerInVipExcludeList ignores short numeric tokens and blank entries`() {
        val vipList = setOf("", "   ", "123", "+91-9876543210")
        assertFalse(
            JarvisCallManager.isCallerInVipExcludeList(
                phoneNumber = "+919111222123",
                contactName = "Courier",
                vipList = vipList
            )
        )
        assertTrue(
            JarvisCallManager.isCallerInVipExcludeList(
                phoneNumber = "98765 43210",
                contactName = "Courier",
                vipList = vipList
            )
        )
    }

    // =========================================================================
    // 2. Multilingual Outbound Call Command Parser
    // =========================================================================

    @Test
    fun `extractExplicitLanguageFromCommand detects explicit language hints`() {
        assertEquals(
            "bn-IN",
            OutboundCallCommandParser.extractExplicitLanguageFromCommand(
                "Hey Jarvis, call Rahul in Bengali and ask about the report"
            )
        )
        assertEquals(
            "hi-IN",
            OutboundCallCommandParser.extractExplicitLanguageFromCommand(
                "राहुल को हिंदी में कॉल करके बोलो मीटिंग शाम को है"
            )
        )
        assertEquals(
            "en-IN",
            OutboundCallCommandParser.extractExplicitLanguageFromCommand(
                "Call Amit and talk in English about the invoice"
            )
        )
        assertEquals(
            "",
            OutboundCallCommandParser.extractExplicitLanguageFromCommand(
                "Hey Jarvis, call Rahul and ask about tomorrow's meeting"
            )
        )
    }

    @Test
    fun `extractContactAndGoalFromText parses English Hindi Hinglish and Bengali commands`() {
        // English command with wake word and conversation goal
        val (enTarget, enGoal) = OutboundCallCommandParser.extractContactAndGoalFromText(
            "Hey Jarvis, call Rahul and talk about tomorrow's 5 PM meeting"
        )
        assertEquals("Rahul", enTarget)
        assertEquals("tomorrow's 5 PM meeting", enGoal)

        // Hindi command
        val (hiTarget, hiGoal) = OutboundCallCommandParser.extractContactAndGoalFromText(
            "राहुल को कॉल करके बोलो मैं शाम 4 बजे ऑफिस पहुँचूँगा"
        )
        assertEquals("राहुल", hiTarget)
        assertEquals("मैं शाम 4 बजे ऑफिस पहुँचूँगा", hiGoal)

        // Hinglish command without goal
        val (hinglishTarget, hinglishGoal) = OutboundCallCommandParser.extractContactAndGoalFromText(
            "Jarvis, Rahul ko call karo"
        )
        assertEquals("Rahul", hinglishTarget)
        assertEquals("", hinglishGoal)

        // Bengali command with goal
        val (bnTarget, bnGoal) = OutboundCallCommandParser.extractContactAndGoalFromText(
            "রাহুলকে কল করে বলো কাল দেখা হবে"
        )
        assertEquals("রাহুল", bnTarget)
        assertEquals("কাল দেখা হবে", bnGoal)
    }

    @Test
    fun `scorePhonebookNameMatch ranks exact prefix and token matches properly`() {
        val exactScore = OutboundCallCommandParser.scorePhonebookNameMatch("rahul", "rahul")
        val prefixScore = OutboundCallCommandParser.scorePhonebookNameMatch("rahul", "rahul sharma")
        val tokenScore = OutboundCallCommandParser.scorePhonebookNameMatch("sharma", "rahul sharma")
        val partialPrefixScore = OutboundCallCommandParser.scorePhonebookNameMatch("rah", "rahul sharma")
        val partialTokenScore = OutboundCallCommandParser.scorePhonebookNameMatch("sha", "rahul sharma")
        val unmatchedScore = OutboundCallCommandParser.scorePhonebookNameMatch("vikram", "rahul sharma")

        assertEquals(100, exactScore)
        assertTrue(exactScore > prefixScore)
        assertTrue(prefixScore >= tokenScore)
        assertTrue(tokenScore > partialPrefixScore)
        assertTrue(partialPrefixScore > partialTokenScore)
        assertTrue(partialTokenScore > 0)
        assertEquals(0, unmatchedScore)
    }

    // =========================================================================
    // 3. Pre-Call Phone & Regional Language Normalization
    // =========================================================================

    @Test
    fun `normalizePhoneNumber canonicalizes Indian mobile numbers to E164`() {
        assertEquals("+919830123456", PreCallGeoLanguageResolver.normalizePhoneNumber("98301 23456"))
        assertEquals("+919830123456", PreCallGeoLanguageResolver.normalizePhoneNumber("09830123456"))
        assertEquals("+919830123456", PreCallGeoLanguageResolver.normalizePhoneNumber("919830123456"))
        assertEquals("+919830123456", PreCallGeoLanguageResolver.normalizePhoneNumber("+91-98301-23456"))
        assertEquals("", PreCallGeoLanguageResolver.normalizePhoneNumber("   "))
    }

    @Test
    fun `normalizeLanguageInput and languageLabelForCode map strict three supported languages`() {
        assertEquals("bn-IN", PreCallGeoLanguageResolver.normalizeLanguageInput("Bengali"))
        assertEquals("bn-IN", PreCallGeoLanguageResolver.normalizeLanguageInput("Benglish"))
        assertEquals("bn-IN", PreCallGeoLanguageResolver.normalizeLanguageInput("বাংলা"))
        assertEquals("hi-IN", PreCallGeoLanguageResolver.normalizeLanguageInput("Hinglish"))
        assertEquals("hi-IN", PreCallGeoLanguageResolver.normalizeLanguageInput("Hindi"))
        assertEquals("", PreCallGeoLanguageResolver.normalizeLanguageInput("Tamil"))
        assertEquals("en-IN", PreCallGeoLanguageResolver.normalizeLanguageInput("en-US"))

        assertEquals("Benglish", PreCallGeoLanguageResolver.languageLabelForCode("bn-IN"))
        assertEquals("Hinglish", PreCallGeoLanguageResolver.languageLabelForCode("hi-IN"))
        assertEquals("English", PreCallGeoLanguageResolver.languageLabelForCode("en-IN"))
        assertEquals("Hinglish", PreCallGeoLanguageResolver.languageLabelForCode("mr-IN"))
    }
}
