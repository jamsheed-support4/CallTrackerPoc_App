package com.example.calltrackerpoc.whatsapp

import com.example.calltrackerpoc.whatsapp.WaFixtures.T0
import com.example.calltrackerpoc.whatsapp.WaFixtures.WA_BUSINESS
import com.example.calltrackerpoc.whatsapp.WaFixtures.message
import com.example.calltrackerpoc.whatsapp.WaFixtures.missed
import com.example.calltrackerpoc.whatsapp.WaFixtures.ongoing
import com.example.calltrackerpoc.whatsapp.WaFixtures.outgoing
import com.example.calltrackerpoc.whatsapp.WaFixtures.ringing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppCallRulesTest {

    @Test fun messageNotificationIsNeverACallCandidate() {
        assertFalse(WhatsAppCallRules.isCallCandidate(message()))
        assertNull(WhatsAppCallRules.classify(message()))
        // Even a message whose text mentions a call.
        assertNull(WhatsAppCallRules.classify(message(text = "Missed voice call? call me back")))
    }

    @Test fun messageWithoutCategoryIsNotACandidate() {
        val n = message().copy(category = null)
        assertFalse(WhatsAppCallRules.isCallCandidate(n))
    }

    @Test fun otherPackagesAreIgnored() {
        val n = ringing().copy(packageName = "org.telegram.messenger")
        assertFalse(WhatsAppCallRules.isCallCandidate(n))
        assertNull(WhatsAppCallRules.classify(n))
    }

    @Test fun whatsAppBusinessIsHandled() {
        assertEquals(WaCallKind.RINGING, WhatsAppCallRules.classify(ringing(pkg = WA_BUSINESS)))
    }

    @Test fun classifiesEachCallState() {
        assertEquals(WaCallKind.RINGING, WhatsAppCallRules.classify(ringing()))
        assertEquals(WaCallKind.OUTGOING, WhatsAppCallRules.classify(outgoing()))
        assertEquals(WaCallKind.OUTGOING, WhatsAppCallRules.classify(outgoing(text = "Ringing…")))
        assertEquals(WaCallKind.ONGOING, WhatsAppCallRules.classify(ongoing(whenMillis = T0)))
        assertEquals(WaCallKind.MISSED, WhatsAppCallRules.classify(missed(whenMillis = T0)))
    }

    @Test fun categoryAloneIsEnough() {
        // No channel, no actions, no text: category "call" without ringing => outgoing.
        val bare = outgoing().copy(channelId = null, actions = emptyList(), text = null)
        assertEquals(WaCallKind.OUTGOING, WhatsAppCallRules.classify(bare))
    }

    @Test fun channelAndActionsWorkWithoutCategory() {
        val ring = ringing().copy(category = null, text = null)
        assertEquals(WaCallKind.RINGING, WhatsAppCallRules.classify(ring))
        val chrono = ongoing(whenMillis = T0).copy(category = null, channelId = "calls", text = null)
        assertEquals(WaCallKind.ONGOING, WhatsAppCallRules.classify(chrono))
    }

    @Test fun ongoingTextWithoutChronometer() {
        val n = ongoing(whenMillis = 0).copy(chronometer = false)
        assertEquals(WaCallKind.ONGOING, WhatsAppCallRules.classify(n))
    }

    @Test fun contactNameFromTitle() {
        assertEquals("Alice", WhatsAppCallRules.contactName(ringing(title = "  Alice ")))
        assertEquals("Alice", WhatsAppCallRules.contactName(missed(title = "Alice (3)", whenMillis = T0)))
        assertNull(WhatsAppCallRules.contactName(missed(title = "WhatsApp", whenMillis = T0)))
        assertNull(WhatsAppCallRules.contactName(ringing(title = "")))
    }

    @Test fun phoneNumberTitles() {
        assertTrue(WhatsAppCallRules.looksLikePhoneNumber("+91 98765 43210"))
        assertTrue(WhatsAppCallRules.looksLikePhoneNumber("(555) 123-4567"))
        assertFalse(WhatsAppCallRules.looksLikePhoneNumber("Alice"))
        assertFalse(WhatsAppCallRules.looksLikePhoneNumber("Team 42"))
        assertFalse(WhatsAppCallRules.looksLikePhoneNumber("123"))
    }

    @Test fun patternsAreConfigurable() {
        val saved = WhatsAppCallRules.patterns
        try {
            WhatsAppCallRules.patterns = saved.copy(answerActions = listOf("contestar"))
            val n = ringing().copy(actions = listOf("Rechazar", "Contestar"), text = null, category = null)
            assertEquals(WaCallKind.RINGING, WhatsAppCallRules.classify(n))
        } finally {
            WhatsAppCallRules.patterns = saved
        }
    }

    @Test fun combinedMissed_countTitleOrNameList() {
        val combined = missed(title = "2 missed voice calls", whenMillis = T0, text = "Team, Sreehari").copy(actions = emptyList())
        assertEquals(WaCallKind.COMBINED_MISSED, WhatsAppCallRules.classify(combined))
        // Count title alone is enough, whatever the actions.
        assertEquals(WaCallKind.COMBINED_MISSED,
            WhatsAppCallRules.classify(missed(title = "3 missed video calls", whenMillis = T0, text = "A, B, C")))
        assertEquals(WaCallKind.COMBINED_MISSED,
            WhatsAppCallRules.classify(missed(title = "2 missed calls", whenMillis = T0, text = "A, B")))
        // No Call back and a list of names, even with an unknown title.
        assertEquals(WaCallKind.COMBINED_MISSED,
            WhatsAppCallRules.classify(missed(title = "WhatsApp", whenMillis = T0, text = "Alice, Bob").copy(actions = emptyList())))
        // Ordinary per-contact missed notifications, including a count in the text.
        assertEquals(WaCallKind.MISSED, WhatsAppCallRules.classify(missed(title = "Sreehari", whenMillis = T0, text = "2 missed calls")))
        assertEquals(WaCallKind.MISSED, WhatsAppCallRules.classify(missed(title = "Smith, John", whenMillis = T0)))
        assertEquals(WaCallKind.MISSED,
            WhatsAppCallRules.classify(missed(title = "Team", whenMillis = T0, text = "Missed call from Sindhu Chechi")))
    }

    @Test fun combinedMissedIgnoresTheSummaryFlag() {
        val n = missed(title = "Alice", whenMillis = T0, summary = true)
        assertEquals(WaCallKind.MISSED, WhatsAppCallRules.classify(n))
    }

    @Test fun groupCallRinging_ignoreOpenIsRingingNotOutgoing() {
        val heads = outgoing(title = "Team", text = "Group voice call from Sindhu…").copy(actions = listOf("Ignore", "Open"))
        assertEquals(WaCallKind.RINGING, WhatsAppCallRules.classify(heads))
        // The group text alone (no actions) is ringing too, voice or video.
        assertEquals(WaCallKind.RINGING,
            WhatsAppCallRules.classify(heads.copy(actions = emptyList(), text = "Group video call from Sindhu…")))
        assertTrue(WhatsAppCallRules.isGroupCall(heads))
        assertFalse(WhatsAppCallRules.isGroupCall(ringing()))
        assertFalse(WhatsAppCallRules.isGroupCall(outgoing()))
    }

    @Test fun groupCallOngoingTexts() {
        for (text in listOf("Ongoing group voice call", "Voice call - waiting for others…")) {
            val n = ongoing(title = "Team", whenMillis = T0).copy(text = text)
            assertEquals(text, WaCallKind.ONGOING, WhatsAppCallRules.classify(n))
            assertEquals(text, WaCallKind.ONGOING, WhatsAppCallRules.classify(n.copy(chronometer = false)))
            assertTrue(text, WhatsAppCallRules.isGroupCall(n))
        }
    }
}
