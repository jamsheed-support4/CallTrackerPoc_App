package com.example.calltrackerpoc.whatsapp

import com.example.calltrackerpoc.CubeFileParser
import com.example.calltrackerpoc.whatsapp.CubeMatcher.FALLBACK_AFTER_MS
import com.example.calltrackerpoc.whatsapp.CubeMatcher.SETTLE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class CubeMatcherTest {

    private val ist = ZoneId.of("Asia/Kolkata")
    /** 2026-11-10 16:45:00 IST plus [sec] seconds. */
    private fun t(sec: Long) = LocalDateTime.of(2026, 11, 10, 16, 45, 0).atZone(ist).toInstant().toEpochMilli() + sec * 1000

    private fun stamp(sec: Long): String =
        LocalDateTime.of(2026, 11, 10, 16, 45, 0).plusSeconds(sec).let {
            "%04d%02d%02d-%02d%02d%02d".format(it.year, it.monthValue, it.dayOfMonth, it.hour, it.minute, it.second)
        }

    /** A Cube WhatsApp file whose timestamp is [startSec] and which was last written at [endSec]. */
    private fun cube(contact: String, startSec: Long, endSec: Long, prefix: String = "whatsapp"): CubeFileSeen {
        val name = "${prefix}_${stamp(startSec)}_$contact.amr"
        return CubeFileSeen(name, t(endSec), 1_000, CubeFileParser.parse(name, ist)!!)
    }

    private fun call(
        key: String,
        contact: String = "ashin Brdgn",
        connectSec: Long?,
        startSec: Long = (connectSec ?: 0) - 10,
        direction: String = "outgoing",
        durationSec: Long = 60,
        hasRecording: Boolean = false,
        phone: String? = null,
    ) = WaCallCandidate(key, contact, phone, direction, t(startSec), connectSec?.let(::t), durationSec, hasRecording)

    private fun plan(
        files: List<CubeFileSeen>,
        calls: List<WaCallCandidate>,
        nowSec: Long,
        processed: Set<String> = emptySet(),
        sinceSec: Long = -3600,
    ) = CubeMatcher.plan(files, calls, processed, t(sinceSec), t(nowSec))

    @Test fun exactMatch_attaches() {
        val f = cube("ashin Brdgn", startSec = 2, endSec = 62)
        val result = plan(listOf(f), listOf(call("A", connectSec = 0)), nowSec = 62 + 31)
        assertEquals(listOf(f to CubeDecision.Attach("A")), result)
    }

    @Test fun nameCompare_ignoresCaseAndExtraSpaces() {
        val f = cube("Ashin  BRDGN", startSec = 2, endSec = 62)
        val result = plan(listOf(f), listOf(call("A", contact = " ashin brdgn ", connectSec = 0)), nowSec = 100)
        assertEquals(CubeDecision.Attach("A"), result.single().second)
    }

    @Test fun matchesOnConnectTime_notRingStart() {
        // Rang for 100 s: start is outside the window, connect is inside.
        val f = cube("ashin Brdgn", startSec = 150, endSec = 200)
        val c = call("A", connectSec = 148, startSec = 0)
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 240).single().second)
    }

    @Test fun olderCallWithoutConnectTime_usesStart() {
        val f = cube("ashin Brdgn", startSec = 30, endSec = 90)
        val c = call("A", connectSec = null, startSec = 0)
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 130).single().second)
    }

    @Test fun twoCallsSameNameCloseTogether_eachGetsItsOwnFile() {
        val f1 = cube("ashin Brdgn", startSec = 1, endSec = 40)
        val f2 = cube("ashin Brdgn", startSec = 61, endSec = 100)
        val calls = listOf(call("A", connectSec = 0), call("B", connectSec = 60))
        // Files in any order: processed oldest first, closest call wins, a call takes one file.
        val result = plan(listOf(f2, f1), calls, nowSec = 200).toMap()
        assertEquals(CubeDecision.Attach("A"), result[f1])
        assertEquals(CubeDecision.Attach("B"), result[f2])
    }

    @Test fun callAlreadyHavingRecording_isNotReused() {
        val f = cube("ashin Brdgn", startSec = 1, endSec = 40)
        val result = plan(listOf(f), listOf(call("A", connectSec = 0, hasRecording = true)), nowSec = 80)
        assertEquals(CubeDecision.Wait, result.single().second)
    }

    @Test fun noMatch_waitsThenFallsBackAfterFiveMinutes() {
        val f = cube("ashin Brdgn", startSec = 0, endSec = 60)
        val other = call("X", contact = "Someone else", connectSec = 0)
        assertEquals(CubeDecision.Wait, plan(listOf(f), listOf(other), nowSec = 60 + 4 * 60).single().second)
        assertEquals(
            CubeDecision.Fallback,
            plan(listOf(f), listOf(other), nowSec = 60 + FALLBACK_AFTER_MS / 1000).single().second,
        )
    }

    @Test fun outsideTwoMinutes_noMatch() {
        val f = cube("ashin Brdgn", startSec = 200, endSec = 260)
        assertEquals(CubeDecision.Fallback, plan(listOf(f), listOf(call("A", connectSec = 0)), nowSec = 1000).single().second)
    }

    @Test fun missedCall_ignored() {
        val f = cube("ashin Brdgn", startSec = 2, endSec = 60)
        val calls = listOf(
            call("M", connectSec = null, startSec = 0, direction = "missed", durationSec = 0),
            call("N", connectSec = null, startSec = 1, direction = "outgoing", durationSec = 0),  // not answered
        )
        assertEquals(CubeDecision.Fallback, plan(listOf(f), calls, nowSec = 60 + 300).single().second)
    }

    @Test fun alreadyProcessedFile_skipped() {
        val f = cube("ashin Brdgn", startSec = 2, endSec = 62)
        assertTrue(plan(listOf(f), listOf(call("A", connectSec = 0)), nowSec = 100, processed = setOf(f.name)).isEmpty())
    }

    @Test fun fileStillBeingWritten_skipped() {
        val f = cube("ashin Brdgn", startSec = 2, endSec = 62)
        assertTrue(plan(listOf(f), listOf(call("A", connectSec = 0)), nowSec = 62 + SETTLE_MS / 1000 - 1).isEmpty())
    }

    @Test fun fileFromBeforeRecordingWasSwitchedOn_skipped() {
        val f = cube("ashin Brdgn", startSec = 2, endSec = 62)
        assertTrue(plan(listOf(f), listOf(call("A", connectSec = 0)), nowSec = 1000, sinceSec = 3).isEmpty())
    }

    @Test fun phoneFile_neverGoesToWhatsAppCall() {
        val f = cube("918943379345", startSec = 2, endSec = 62, prefix = "phone")
        val c = call("A", contact = "+91 89433 79345", connectSec = 0)
        assertTrue(plan(listOf(f), listOf(c), nowSec = 1000).isEmpty())
        assertNull(CubeMatcher.findCall(f.parsed, listOf(c)))
    }

    @Test fun numberOnlyName_matchesFormattedNumberOrPhone() {
        val f = cube("918943379345", startSec = 2, endSec = 62)
        val byTitle = call("A", contact = "+91 89433 79345", connectSec = 0)
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(byTitle), nowSec = 100).single().second)
        val byPhone = call("B", contact = "Ashin", phone = "+918943379345", connectSec = 0)
        assertEquals(CubeDecision.Attach("B"), plan(listOf(f), listOf(byPhone), nowSec = 100).single().second)
    }

    @Test fun fallbackKey_isStable() {
        assertEquals(CubeMatcher.fallbackClientKey("a.amr", 10), CubeMatcher.fallbackClientKey("a.amr", 10))
        assertNotEquals(CubeMatcher.fallbackClientKey("a.amr", 10), CubeMatcher.fallbackClientKey("a.amr", 11))
        assertEquals(32, CubeMatcher.fallbackClientKey("a.amr", 10).length)
    }

    @Test fun notificationsSuspect_needsTwoCountedFallbacksIn24h() {
        val now = t(0)
        val hour = 3_600_000L
        assertFalse(CubeMatcher.notificationsSuspect(listOf(now - hour to true), now))
        assertTrue(CubeMatcher.notificationsSuspect(listOf(now - hour to true, now - 2 * hour to true), now))
        // Made while tracking was off / no access: not counted.
        assertFalse(CubeMatcher.notificationsSuspect(listOf(now - hour to true, now - 2 * hour to false), now))
        // Older than 24 h: not counted.
        assertFalse(CubeMatcher.notificationsSuspect(listOf(now - hour to true, now - 25 * hour to true), now))
    }
}
