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

    /**
     * A Cube WhatsApp file whose timestamp is [startSec] and which was last written at [endSec];
     * its audio is as long as Cube was writing it, unless [audioMs] says otherwise (null = unreadable).
     */
    private fun cube(
        contact: String,
        startSec: Long,
        endSec: Long,
        prefix: String = "whatsapp",
        audioMs: Long? = (endSec - startSec) * 1000,
    ): CubeFileSeen {
        val name = "${prefix}_${stamp(startSec)}_$contact.amr"
        return CubeFileSeen(name, t(endSec), 1_000, CubeFileParser.parse(name, ist)!!, audioMs)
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
        growth: Map<String, CubeGrowth> = emptyMap(),
        inProgress: List<WaCallInProgress> = emptyList(),
    ) = CubeMatcher.plan(files, calls, processed, t(sinceSec), t(nowSec), inProgress, growth)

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

    @Test fun callAlreadyHavingRecording_laterFileIsFragment() {
        // Not attached a second time, and not turned into a Cube-only call either.
        val f = cube("ashin Brdgn", startSec = 1, endSec = 40)
        val result = plan(listOf(f), listOf(call("A", connectSec = 0, hasRecording = true)), nowSec = 80)
        assertEquals(CubeDecision.Fragment("A"), result.single().second)
    }

    @Test fun cubeOnlyCall_neverMatched() {
        val f = cube("ashin Brdgn", startSec = 1, endSec = 40)
        val cubeOnly = call("C", connectSec = 0, hasRecording = true).copy(cubeOnly = true)
        assertEquals(CubeDecision.Wait, plan(listOf(f), listOf(cubeOnly), nowSec = 80).single().second)
    }

    // ---------- whole-call matching, calls in progress, split recordings ----------

    /** Epoch millis of 2026-11-10 [h]:[m]:[s] IST. */
    private fun at(h: Int, m: Int, s: Int) = LocalDateTime.of(2026, 11, 10, h, m, s).atZone(ist).toInstant().toEpochMilli()

    /** A Cube file stamped [h]:[m]:[s], last written [writtenSec] later, [audioSec] long. */
    private fun cubeAt(contact: String, h: Int, m: Int, s: Int, writtenSec: Long, audioSec: Long): CubeFileSeen {
        val name = "whatsapp_20261110-%02d%02d%02d_$contact.amr".format(h, m, s)
        return CubeFileSeen(name, at(h, m, s) + writtenSec * 1000, 1_000 + audioSec, CubeFileParser.parse(name, ist)!!, audioSec * 1000)
    }

    @Test fun realCase_splitRecordingOfSixMinuteCall_oneCallLongestFileNoFallback() {
        // Incoming 21:10:05–21:16:14 (6:09). Cube saved a 1 s file at 21:10 and a 2 s file at 21:16.
        val start = at(21, 10, 5)
        val first = cubeAt("Umma", 21, 10, 6, writtenSec = 1, audioSec = 1)
        val second = cubeAt("Umma", 21, 16, 12, writtenSec = 2, audioSec = 2)
        val files = listOf(first, second)
        val live = listOf(WaCallInProgress("Umma", start, start))
        val done = listOf(WaCallCandidate("U", "Umma", null, "incoming", start, start, 369, hasRecording = false))
        fun plan(now: Long, calls: List<WaCallCandidate>, inProgress: List<WaCallInProgress>) =
            CubeMatcher.plan(files, calls, emptySet(), at(20, 0, 0), now, inProgress).toMap()

        // 21:15:30: the first file is 5+ minutes old but the call is still in progress.
        assertEquals(mapOf(first to CubeDecision.WaitForCall), plan(at(21, 15, 30), emptyList(), live))
        // 21:16:20: the call has ended; the second file is still being written, so nothing is decided yet.
        assertEquals(mapOf(first to CubeDecision.Wait), plan(at(21, 16, 20), done, emptyList()))
        // 21:17:00: both files belong to the call; the 2 s one is attached, the 1 s one is a fragment.
        val result = plan(at(21, 17, 0), done, emptyList())
        assertEquals(mapOf(second to CubeDecision.Attach("U"), first to CubeDecision.Fragment("U")), result)
        assertFalse(result.values.any { it == CubeDecision.Fallback })
        // Much later (e.g. the sync didn't run for a while): still no fallback.
        assertEquals(result, plan(at(22, 0, 0), done, emptyList()))
    }

    @Test fun realCase_firstFileAlreadyAttached_secondIsFragment() {
        // A run between the two files attached the 1 s file: the 2 s file is a fragment, not a Cube-only call.
        val start = at(21, 10, 5)
        val second = cubeAt("Umma", 21, 16, 12, writtenSec = 2, audioSec = 2)
        val done = listOf(WaCallCandidate("U", "Umma", null, "incoming", start, start, 369, hasRecording = true))
        val result = CubeMatcher.plan(listOf(second), done, emptySet(), at(20, 0, 0), at(21, 30, 0))
        assertEquals(CubeDecision.Fragment("U"), result.single().second)
    }

    @Test fun realCase_slashesInContactName_cubeUnderscores_oneCallNoFallback() {
        // Contact saved as id/year/name; Cube can't write "/" in a file name and used "_".
        val contact = "861/2005/Sreepa S"
        val start = at(11, 20, 0)
        val file = cubeAt("861_2005_Sreepa S", 11, 20, 8, writtenSec = 240, audioSec = 240)
        assertEquals("861_2005_Sreepa S", file.parsed.contactName)
        val files = listOf(file)
        val live = listOf(WaCallInProgress(contact, start, at(11, 20, 7)))
        val done = listOf(WaCallCandidate("S", contact, null, "outgoing", start, at(11, 20, 7), 245, hasRecording = false))

        // Call still going (or ended but not in history yet) 5+ minutes after the file settled: wait, no fallback.
        val during = CubeMatcher.plan(files, emptyList(), emptySet(), at(10, 0, 0), at(11, 30, 0), live)
        assertEquals(CubeDecision.WaitForCall, during.single().second)
        // Call ended: the recording goes to the notification call.
        val after = CubeMatcher.plan(files, done, emptySet(), at(10, 0, 0), at(11, 30, 0))
        assertEquals(CubeDecision.Attach("S"), after.single().second)
        // Much later: still the same call, never a Cube-only one.
        assertEquals(after, CubeMatcher.plan(files, done, emptySet(), at(10, 0, 0), at(13, 0, 0)))
        assertEquals("S", CubeMatcher.findCall(file.parsed, done)?.clientKey)
    }

    @Test fun nameCompare_ignoresCharactersCubeCantWriteAndEmoji() {
        // WhatsApp title -> what Cube puts in the file name.
        val pairs = listOf(
            "Ravi: Sales" to "Ravi_ Sales",
            "Who? Client" to "Who_ Client",
            "A*B|C" to "A_B_C",
            "Back\\slash \"Q\" <x>" to "Back_slash _Q_ _x_",
            "Sreepa  S" to "Sreepa S",
            "Anu 🌸 Kollam" to "Anu 🌸 Kollam",
            "Anu 🌸 Kollam" to "Anu _ Kollam",
            "😀 Binu" to "Binu",
        )
        for ((title, inFile) in pairs) {
            val f = cube(inFile, startSec = 2, endSec = 62)
            val c = call("A", contact = title, connectSec = 0)
            assertEquals("$title vs $inFile", CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 100).single().second)
            val live = listOf(WaCallInProgress(title, t(-10), t(0)))
            assertEquals(
                "in progress: $title vs $inFile",
                CubeDecision.WaitForCall,
                CubeMatcher.plan(listOf(f), emptyList(), emptySet(), t(-3600), t(1000), live).single().second,
            )
        }
    }

    @Test fun contactsDifferingOnlyByDigits_neverMatch() {
        val f = cube("861_2005_Sreepa S", startSec = 2, endSec = 62)
        for (other in listOf("862/2005/Sreepa S", "861/2006/Sreepa S", "8612005/Sreepa S", "861/2005/Sreepa S2")) {
            val c = call("X", contact = other, connectSec = 0)
            assertEquals(other, CubeDecision.Fallback, plan(listOf(f), listOf(c), nowSec = 62 + 300).single().second)
            val live = listOf(WaCallInProgress(other, t(-10), t(0)))
            assertEquals(
                "in progress: $other",
                CubeDecision.Fallback,
                CubeMatcher.plan(listOf(f), emptyList(), emptySet(), t(-3600), t(62 + 300), live).single().second,
            )
        }
    }

    @Test fun twentyMinuteCall_filesOnlyAtStart_waitThenAttachLongest() {
        val a = cube("ashin Brdgn", startSec = 2, endSec = 5).copy(durationMs = 3_000)
        val b = cube("ashin Brdgn", startSec = 40, endSec = 45).copy(durationMs = 5_000)
        val live = listOf(WaCallInProgress("Ashin Brdgn", t(-10), t(0)))
        // 12 minutes in: both files long settled, but the call is still going.
        val during = CubeMatcher.plan(listOf(a, b), emptyList(), emptySet(), t(-3600), t(12 * 60), live)
        assertEquals(listOf(a to CubeDecision.WaitForCall, b to CubeDecision.WaitForCall), during)
        // Ended after 20 minutes: the longer file goes to the call.
        val c = call("A", connectSec = 0, durationSec = 20 * 60)
        val after = plan(listOf(a, b), listOf(c), nowSec = 20 * 60 + 60).toMap()
        assertEquals(mapOf(b to CubeDecision.Attach("A"), a to CubeDecision.Fragment("A")), after)
    }

    @Test fun fileNearEndOfLongCall_matches() {
        // 10-minute call; Cube's only file is stamped 9.5 minutes in.
        val f = cube("ashin Brdgn", startSec = 570, endSec = 600)
        val c = call("A", connectSec = 0, durationSec = 600)
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 700).single().second)
        // More than 2 minutes after hang-up: not this call.
        val late = cube("ashin Brdgn", startSec = 600 + 121, endSec = 760)
        assertEquals(CubeDecision.Fallback, plan(listOf(late), listOf(c), nowSec = 760 + 300).single().second)
    }

    @Test fun noNotificationCall_fallbackStillWorks() {
        val f = cube("ashin Brdgn", startSec = 0, endSec = 60)
        // Tracker has a call in progress, but with someone else, and one stuck for 7 hours.
        val others = listOf(
            WaCallInProgress("Someone else", t(0), t(0)),
            WaCallInProgress("ashin Brdgn", t(-7 * 3600), t(-7 * 3600)),
        )
        val now = t(60) + FALLBACK_AFTER_MS
        assertEquals(CubeDecision.Wait, CubeMatcher.plan(listOf(f), emptyList(), emptySet(), t(-3600), now - 1000, others).single().second)
        assertEquals(CubeDecision.Fallback, CubeMatcher.plan(listOf(f), emptyList(), emptySet(), t(-3600), now, others).single().second)
    }

    @Test fun callInProgress_doesNotHoldBackFileFromBeforeIt() {
        // Earlier unmatched file; a new call with the same contact started 10 minutes later.
        val f = cube("ashin Brdgn", startSec = 0, endSec = 60)
        val live = listOf(WaCallInProgress("ashin Brdgn", t(660), t(665)))
        val result = CubeMatcher.plan(listOf(f), emptyList(), emptySet(), t(-3600), t(700), live)
        assertEquals(CubeDecision.Fallback, result.single().second)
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

    @Test fun unansweredOutgoing_15sCubeFile_handledNoFallback() {
        // Agent called, nobody picked up: Cube recorded 15 s of ringing.
        val f = cube("ashin Brdgn", startSec = 1, endSec = 16).copy(durationMs = 15_000)
        val c = call("N", connectSec = null, startSec = 0, direction = "outgoing", durationSec = 0)
        assertEquals(CubeDecision.Unanswered("N"), plan(listOf(f), listOf(c), nowSec = 16 + 31).single().second)
        // Long after: still handled, never a Cube-only call.
        assertEquals(CubeDecision.Unanswered("N"), plan(listOf(f), listOf(c), nowSec = 3600).single().second)
        assertNull(CubeMatcher.findCall(f.parsed, listOf(c)))
    }

    @Test fun missedCall_7sCubeFile_handledNoFallback() {
        val f = cube("ashin Brdgn", startSec = 0, endSec = 7).copy(durationMs = 7_000)
        val c = call("M", connectSec = null, startSec = 0, direction = "missed", durationSec = 0)
        assertEquals(CubeDecision.Unanswered("M"), plan(listOf(f), listOf(c), nowSec = 7 + 31).single().second)
        assertEquals(CubeDecision.Unanswered("M"), plan(listOf(f), listOf(c), nowSec = 3600).single().second)
    }

    @Test fun unansweredCall_usesNormalisedNames() {
        val f = cube("861_2005_Sreepa S", startSec = 2, endSec = 12)
        val c = call("M", contact = "861/2005/Sreepa S", connectSec = null, startSec = 0, direction = "missed", durationSec = 0)
        assertEquals(CubeDecision.Unanswered("M"), plan(listOf(f), listOf(c), nowSec = 3600).single().second)
    }

    @Test fun unansweredCall_otherContactOrTime_stillFallsBack() {
        val f = cube("ashin Brdgn", startSec = 0, endSec = 10)
        val otherContact = call("X", contact = "Someone else", connectSec = null, startSec = 0, direction = "missed", durationSec = 0)
        val otherTime = call("Y", connectSec = null, startSec = 600, direction = "outgoing", durationSec = 0)
        assertEquals(CubeDecision.Fallback, plan(listOf(f), listOf(otherContact, otherTime), nowSec = 10 + 300).single().second)
    }

    @Test fun answeredCallBeatsUnansweredOne() {
        // Unanswered attempt, then a redial 30 s later that was answered: the file is the answered call's.
        val f = cube("ashin Brdgn", startSec = 35, endSec = 95)
        val calls = listOf(
            call("N", connectSec = null, startSec = 0, direction = "outgoing", durationSec = 0),
            call("A", connectSec = 34, startSec = 30),
        )
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), calls, nowSec = 200).single().second)
    }

    // ---------- backend rules (v1.3.3): 15 s before start, 90 s ringing, no empty attach ----------

    @Test fun fileUpTo15sBeforeCallStart_matches() {
        val c = call("A", connectSec = 20, startSec = 0)
        val f = cube("ashin Brdgn", startSec = -15, endSec = 60)
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 200).single().second)
        assertEquals("A", CubeMatcher.findCall(f.parsed, listOf(c))?.clientKey)
    }

    @Test fun fileMoreThan15sBeforeCallStart_doesNotMatch() {
        val c = call("A", connectSec = 20, startSec = 0)
        val f = cube("ashin Brdgn", startSec = -16, endSec = 60)
        assertNull(CubeMatcher.findCall(f.parsed, listOf(c)))
        assertEquals(CubeDecision.Fallback, plan(listOf(f), listOf(c), nowSec = 60 + 300).single().second)
    }

    @Test fun fileStillUpToTwoMinutesAfterHangUp_matches() {
        val c = call("A", connectSec = 0, durationSec = 60)  // hang-up at 60 s
        assertEquals("A", CubeMatcher.findCall(cube("ashin Brdgn", 180, 200).parsed, listOf(c))?.clientKey)
        assertNull(CubeMatcher.findCall(cube("ashin Brdgn", 181, 200).parsed, listOf(c)))
    }

    @Test fun fileDuringRinging_matchesThatCall() {
        // Cube started at dial; the call connected 30 s later.
        val c = call("A", connectSec = 30, startSec = 0)
        val f = cube("ashin Brdgn", startSec = 1, endSec = 90)
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 200).single().second)
    }

    @Test fun realCase_rejectedAttempt3sFile46sBeforeAnsweredCall_notAttached() {
        // Rejected attempt (Cube 3 s file), then an answered call 46 s later with its own file.
        val rejected = cube("ashin Brdgn", startSec = 0, endSec = 3)
        val answeredFile = cube("ashin Brdgn", startSec = 47, endSec = 347)
        val answered = call("A", connectSec = 50, startSec = 46, durationSec = 297)
        assertNull(CubeMatcher.findCall(rejected.parsed, listOf(answered)))
        val result = plan(listOf(rejected, answeredFile), listOf(answered), nowSec = 347 + 300).toMap()
        assertEquals(CubeDecision.Attach("A"), result[answeredFile])
        assertNotEquals(CubeDecision.Attach("A"), result[rejected])
        assertNotEquals(CubeDecision.Fragment("A"), result[rejected])
        // The rejected attempt was tracked as unanswered: its 3 s file is its ringing.
        val withAttempt = listOf(answered, call("N", connectSec = null, startSec = 0, durationSec = 0))
        val r2 = plan(listOf(rejected, answeredFile), withAttempt, nowSec = 347 + 300).toMap()
        assertEquals(CubeDecision.Unanswered("N"), r2[rejected])
        assertEquals(CubeDecision.Attach("A"), r2[answeredFile])
    }

    @Test fun callInProgress_onlyHoldsFilesFromUpTo15sBeforeIt() {
        val live = listOf(WaCallInProgress("ashin Brdgn", t(100), t(110)))
        val near = cube("ashin Brdgn", startSec = 85, endSec = 90)
        val early = cube("ashin Brdgn", startSec = 80, endSec = 82)
        val result = CubeMatcher.plan(listOf(near, early), emptyList(), emptySet(), t(-3600), t(82 + 300), live).toMap()
        assertEquals(CubeDecision.WaitForCall, result[near])
        assertEquals(CubeDecision.Fallback, result[early])
    }

    @Test fun missedCall_90sFile_isRinging() {
        val c = call("M", connectSec = null, startSec = 0, direction = "missed", durationSec = 0)
        val f = cube("ashin Brdgn", startSec = 0, endSec = 90)
        assertEquals(CubeDecision.Unanswered("M"), plan(listOf(f), listOf(c), nowSec = 3600).single().second)
    }

    @Test fun missedCall_over90sFile_keptAsCubeOnlyCall() {
        val c = call("M", connectSec = null, startSec = 0, direction = "missed", durationSec = 0)
        val f = cube("ashin Brdgn", startSec = 0, endSec = 91)
        // Not discarded: waits like any unmatched file, then becomes a Cube-only call.
        assertEquals(CubeDecision.Wait, plan(listOf(f), listOf(c), nowSec = 91 + 60).single().second)
        assertEquals(
            CubeDecision.LongOnUnanswered("M"),
            plan(listOf(f), listOf(c), nowSec = 91 + FALLBACK_AFTER_MS / 1000).single().second,
        )
    }

    @Test fun realCase_48MinuteCubeFileOnMissedCall_notThrownAway() {
        // Cube got stuck recording after a missed call: 48-minute file.
        val c = call("M", connectSec = null, startSec = 0, direction = "missed", durationSec = 0)
        val f = cube("ashin Brdgn", startSec = 2, endSec = 2 + 48 * 60)
        val d = plan(listOf(f), listOf(c), nowSec = 2 + 48 * 60 + 600).single().second
        assertEquals(CubeDecision.LongOnUnanswered("M"), d)
    }

    @Test fun unansweredCall_lengthFromWriteTimeWhenUnreadable() {
        val c = call("N", connectSec = null, startSec = 0, direction = "outgoing", durationSec = 0)
        val short = cube("ashin Brdgn", startSec = 1, endSec = 20, audioMs = null)
        assertEquals(CubeDecision.Unanswered("N"), plan(listOf(short), listOf(c), nowSec = 3600).single().second)
        val long = cube("ashin Brdgn", startSec = 1, endSec = 400, audioMs = null)
        assertEquals(CubeDecision.LongOnUnanswered("N"), plan(listOf(long), listOf(c), nowSec = 3600).single().second)
    }

    @Test fun emptyFile_neverAttached() {
        val c = call("A", connectSec = 0)
        for (audio in listOf(0L, null)) {
            val f = cube("ashin Brdgn", startSec = 2, endSec = 62, audioMs = audio)
            assertEquals("audio=$audio", CubeDecision.Empty("A"), plan(listOf(f), listOf(c), nowSec = 200).single().second)
        }
    }

    @Test fun severalFiles_attachLongestWithAudio_neverTheEmptyOne() {
        val c = call("A", connectSec = 0, durationSec = 600)
        // The unreadable one was written longest, but has no readable audio.
        val unreadable = cube("ashin Brdgn", startSec = 1, endSec = 590, audioMs = null)
        val zero = cube("ashin Brdgn", startSec = 3, endSec = 4, audioMs = 0)
        val short = cube("ashin Brdgn", startSec = 5, endSec = 30, audioMs = 25_000)
        val long = cube("ashin Brdgn", startSec = 300, endSec = 500, audioMs = 200_000)
        val result = plan(listOf(unreadable, zero, short, long), listOf(c), nowSec = 900).toMap()
        assertEquals(
            mapOf(
                long to CubeDecision.Attach("A"),
                short to CubeDecision.Fragment("A"),
                unreadable to CubeDecision.Empty("A"),
                zero to CubeDecision.Empty("A"),
            ),
            result,
        )
    }

    @Test fun onlyEmptyFiles_nothingAttachedNoFallback() {
        val c = call("A", connectSec = 0)
        val a = cube("ashin Brdgn", startSec = 2, endSec = 3, audioMs = 0)
        val b = cube("ashin Brdgn", startSec = 10, endSec = 62, audioMs = null)
        val result = plan(listOf(a, b), listOf(c), nowSec = 3600).toMap()
        assertEquals(mapOf(a to CubeDecision.Empty("A"), b to CubeDecision.Empty("A")), result)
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

    // --- stuck Cube: still recording after the call ended (call A: connect 0, 60 s → ended at 60) ---

    @Test fun stuck_stillGrowingTwoMinutesAfterCallEnded_stillRecording() {
        val c = call("A", connectSec = 0, durationSec = 60)
        val f = cube("ashin Brdgn", startSec = 2, endSec = 60 + 121)
        assertEquals(listOf(f to CubeDecision.StillRecording("A")), plan(listOf(f), listOf(c), nowSec = 60 + 125))
    }

    @Test fun stuck_lastWrittenWithinTwoMinutesOfEnd_normalSettleRule() {
        val c = call("A", connectSec = 0, durationSec = 60)
        val f = cube("ashin Brdgn", startSec = 2, endSec = 60 + 110)
        // Still being written, not stuck: nothing decided yet (unchanged behaviour).
        assertTrue(plan(listOf(f), listOf(c), nowSec = 60 + 115).isEmpty())
        // Usual 30 s settle, no stuck mark.
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 60 + 110 + 30).single().second)
    }

    @Test fun stuck_attachedOnceNoSizeChangeFor60s() {
        val c = call("A", connectSec = 0, durationSec = 60)
        val f = cube("ashin Brdgn", startSec = 2, endSec = 300)
        assertEquals(CubeDecision.StillRecording("A"), plan(listOf(f), listOf(c), nowSec = 300 + 59).single().second)
        assertEquals(CubeDecision.Attach("A", stuck = true), plan(listOf(f), listOf(c), nowSec = 300 + 60).single().second)
    }

    @Test fun stuck_sizeChangeSeenAcrossRuns_countsAsGrowing() {
        val c = call("A", connectSec = 0, durationSec = 60)
        // mtime looks old, but the size changed at 400 (seen by an earlier run).
        val f = cube("ashin Brdgn", startSec = 2, endSec = 90)
        val growth = mapOf(f.name to CubeGrowth(size = 1_000, changedAt = t(400)))
        assertEquals(CubeDecision.StillRecording("A"), plan(listOf(f), listOf(c), nowSec = 430, growth = growth).single().second)
        assertEquals(CubeDecision.Attach("A", stuck = true), plan(listOf(f), listOf(c), nowSec = 460, growth = growth).single().second)
    }

    @Test fun stuck_30MinutesAfterCallEnded_attachedEvenIfStillGrowingAndUnreadable() {
        val c = call("A", connectSec = 0, durationSec = 60)
        val limit = 60 + CubeMatcher.MAX_STUCK_MS / 1000
        val growing = cube("ashin Brdgn", startSec = 2, endSec = limit - 1, audioMs = null)
        assertEquals(CubeDecision.StillRecording("A"), plan(listOf(growing), listOf(c), nowSec = limit - 1).single().second)
        assertEquals(CubeDecision.Attach("A", stuck = true), plan(listOf(growing), listOf(c), nowSec = limit).single().second)
    }

    @Test fun stuck_fileStuckFromBeforeThisVersion_attachedAtTheLimitNotWaitingForever() {
        // No size history (older app version), call ended 3 h ago, Cube still writing it.
        val c = call("A", connectSec = 0, durationSec = 60)
        val now = 60 + 3 * 3600L
        val f = cube("ashin Brdgn", startSec = 2, endSec = now - 5, audioMs = null)
        assertEquals(CubeDecision.Attach("A", stuck = true), plan(listOf(f), listOf(c), nowSec = now).single().second)
    }

    @Test fun stuck_otherFilesOfTheCallWaitForIt() {
        val c = call("A", connectSec = 0, durationSec = 60)
        val done = cube("ashin Brdgn", startSec = 2, endSec = 30)
        val stuck = cube("ashin Brdgn", startSec = 31, endSec = 400)
        val waiting = plan(listOf(done, stuck), listOf(c), nowSec = 410).toMap()
        assertEquals(mapOf(done to CubeDecision.Wait, stuck to CubeDecision.StillRecording("A")), waiting)
        val settled = plan(listOf(done, stuck), listOf(c), nowSec = 460).toMap()
        assertEquals(mapOf(done to CubeDecision.Fragment("A"), stuck to CubeDecision.Attach("A", stuck = true)), settled)
    }

    @Test fun stuck_onlyForAnsweredCalls() {
        // Missed call: never StillRecording; the long file becomes a Cube-only call (no audio).
        val c = call("M", connectSec = null, startSec = 0, direction = "missed", durationSec = 0)
        val f = cube("ashin Brdgn", startSec = 2, endSec = 1000)
        assertTrue(plan(listOf(f), listOf(c), nowSec = 1005).isEmpty())
        assertEquals(CubeDecision.LongOnUnanswered("M"), plan(listOf(f), listOf(c), nowSec = 1000 + 300).single().second)
    }

    @Test fun observe_tracksSizeChanges() {
        val f = cube("ashin Brdgn", startSec = 2, endSec = 62)
        val first = CubeMatcher.observe(listOf(f), emptyMap(), emptySet(), t(-3600), t(100))
        assertEquals(mapOf(f.name to CubeGrowth(1_000)), first)
        // Same size: unchanged.
        assertEquals(first, CubeMatcher.observe(listOf(f), first, emptySet(), t(-3600), t(160)))
        // Grew: change time recorded, "noted" kept.
        val grown = CubeMatcher.observe(listOf(f.copy(size = 2_000)), mapOf(f.name to CubeGrowth(1_000, noted = true)), emptySet(), t(-3600), t(220))
        assertEquals(mapOf(f.name to CubeGrowth(2_000, changedAt = t(220), noted = true)), grown)
        // Handled, or a phone_ file: not tracked.
        assertTrue(CubeMatcher.observe(listOf(f), first, setOf(f.name), t(-3600), t(220)).isEmpty())
        val phone = cube("918943379345", startSec = 2, endSec = 62, prefix = "phone")
        assertTrue(CubeMatcher.observe(listOf(phone), emptyMap(), emptySet(), t(-3600), t(100)).isEmpty())
    }

    @Test fun handledFile_neverPlannedAgain_evenIfItChanges() {
        // Rule: a file already uploaded (or otherwise handled) is never decided — so never uploaded — again.
        val c = call("A", connectSec = 0, durationSec = 60)
        val f = cube("ashin Brdgn", startSec = 2, endSec = 62)
        assertEquals(CubeDecision.Attach("A"), plan(listOf(f), listOf(c), nowSec = 100).single().second)
        val later = f.copy(size = 5_000, lastModified = t(500))
        assertTrue(plan(listOf(later), listOf(c), nowSec = 3600, processed = setOf(f.name)).isEmpty())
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
