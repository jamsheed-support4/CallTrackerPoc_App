package com.example.calltrackerpoc.whatsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhoneNumbersTest {

    // ---------- B4: several matching contacts ----------

    @Test fun oneNumber_isUsed() {
        assertEquals("+918943379345", PhoneNumbers.pick(listOf("+918943379345")))
    }

    @Test fun sameNumberInDifferentFormats_acrossContacts_isUsed() {
        // Two saved contacts with the same name, same number written three ways.
        val numbers = listOf("+918943379345", "089433 79345", "+91 89433-79345")
        assertEquals("+918943379345", PhoneNumbers.pick(numbers))
    }

    @Test fun differentNumbers_null() {
        assertNull(PhoneNumbers.pick(listOf("+918943379345", "+919999988888")))
    }

    @Test fun noNumbers_null() {
        assertNull(PhoneNumbers.pick(emptyList()))
        assertNull(PhoneNumbers.pick(listOf("", "  ", "12")))  // too short to be a number
    }

    @Test fun junkEntriesIgnored_realNumberUsed() {
        assertEquals("+918943379345", PhoneNumbers.pick(listOf("", "+918943379345", "123", "8943379345")))
    }

    // ---------- B3: number looked up again at sync time ----------

    private fun queued(key: String, contact: String, phone: String? = null) = WhatsAppStore.QueuedCall(
        clientKey = key, pkg = "com.whatsapp", contact = contact, direction = "incoming",
        startedAt = 1_700_000_000_000L, durationSec = 30, phone = phone,
    )

    @Test fun backfill_fillsOnlyCallsWithoutNumber() {
        val calls = listOf(
            queued("a", "Ravi"),
            queued("b", "Ravi", phone = "+910000000000"),  // already has one: untouched
            queued("c", "Anu"),
            queued("d", "Unknown person"),                   // still not found: left out
        )
        val book = mapOf("Ravi" to "+918943379345", "Anu" to "+919999988888")
        val result = PhoneNumbers.backfill(calls) { book[it] }
        assertEquals(mapOf("a" to "+918943379345", "c" to "+919999988888"), result)
    }

    @Test fun backfill_looksUpEachNameOnce() {
        val calls = listOf(queued("a", "Ravi"), queued("b", "Ravi"), queued("c", "Nobody"), queued("d", "Nobody"))
        val asked = mutableListOf<String>()
        val result = PhoneNumbers.backfill(calls) { asked += it; if (it == "Ravi") "+918943379345" else null }
        assertEquals(listOf("Ravi", "Nobody"), asked)
        assertEquals(mapOf("a" to "+918943379345", "b" to "+918943379345"), result)
    }

    @Test fun backfill_nothingMissing_noLookup() {
        val calls = listOf(queued("a", "Ravi", phone = "+918943379345"))
        val result = PhoneNumbers.backfill(calls) { throw AssertionError("not asked") }
        assertTrue(result.isEmpty())
    }

    @Test fun backfill_blankAnswerIgnored() {
        assertTrue(PhoneNumbers.backfill(listOf(queued("a", "Ravi"))) { "  " }.isEmpty())
    }
}
