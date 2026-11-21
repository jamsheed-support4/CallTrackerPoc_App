package com.example.calltrackerpoc.whatsapp

import com.example.calltrackerpoc.whatsapp.WaFixtures.MemoryStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Replays the real notification log from v1.3.3 (docs/wa-log-2026-11-21.txt, copied to
 * test resources) through the rules and the tracker, the way the listener feeds them:
 * every POSTED line is classified afresh (the logged kind= is ignored), every REMOVED
 * line removes its key, and grace-period ticks fire as the listener schedules them.
 */
class WaLogReplayTest {

    private data class Event(val at: Long, val posted: Boolean, val n: WaNotification)

    /** A finished call reduced to what the dashboard shows. */
    private data class Call(val direction: String, val contact: String, val durationSec: Long, val group: Boolean)

    companion object {
        private const val LOG = "/wa-log-2026-11-21.txt"
        private const val GROUP = "Home Stay Infinity House of Technology Team Osaka 2026"

        private val LINE = Regex(
            """^(\S+ \S+) (POSTED|REMOVED) (\S+) kind=\S+ cat=(\S+) channel=(\S+) title="(.*)" text="(.*)" """ +
                """actions=\[(.*)] chrono=(\w+) ongoing=(\w+) summary=(\w+)(?: group=\w+)? when=(\S+) key=(.+)$""",
        )

        private fun fmt(pattern: String) =
            SimpleDateFormat(pattern, Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

        private fun time(s: String): Long = fmt("yyyy-MM-dd HH:mm:ss.SSS").parse(s)!!.time

        private val events: List<Event> by lazy {
            val text = WaLogReplayTest::class.java.getResourceAsStream(LOG)!!.bufferedReader(Charsets.UTF_8).readText()
            text.lines().mapNotNull { LINE.find(it.trimEnd()) }.map { m ->
                val g = m.groupValues
                val at = time(g[1])
                Event(
                    at = at,
                    posted = g[2] == "POSTED",
                    n = WaNotification(
                        key = g[13],
                        packageName = g[3],
                        category = g[4].takeIf { it != "-" },
                        channelId = g[5].takeIf { it != "-" },
                        actions = g[8].split(", ").filter { it.isNotBlank() },
                        chronometer = g[9].toBoolean(),
                        ongoingFlag = g[10].toBoolean(),
                        isGroupSummary = g[11].toBoolean(),
                        whenMillis = whenOf(g[12], g[1].substring(0, 10), at),
                        title = g[6],
                        text = g[7],
                    ),
                )
            }
        }

        /** The log prints `when` as HH:mm:ss; it is on the event's day, or the day before. */
        private fun whenOf(hms: String, day: String, at: Long): Long {
            if (hms == "-") return 0
            val w = fmt("yyyy-MM-dd HH:mm:ss").parse("$day $hms")!!.time
            return if (w > at + 60_000) w - 24 * 60 * 60 * 1000L else w
        }
    }

    /** Replays the log lines with from <= timestamp <= to (strings compared, "yyyy-MM-dd HH:mm:ss"). */
    private fun replay(from: String = "0", to: String = "9"): List<Call> {
        val tracker = WhatsAppCallTracker(MemoryStore())
        val out = mutableListOf<CompletedCall>()
        fun ticksUntil(t: Long) {
            while (true) {
                val due = (tracker.nextDeadline() ?: return) + 200
                if (due > t) return
                out += tracker.onTick(due)
            }
        }
        val lo = if (from == "0") Long.MIN_VALUE else time("$from.000")
        val hi = if (to == "9") Long.MAX_VALUE else time("$to.999")
        val picked = events.filter { it.at in lo..hi }
        check(picked.isNotEmpty()) { "no log lines between $from and $to" }
        for (e in picked) {
            ticksUntil(e.at)
            out += if (e.posted) tracker.onPosted(e.n, e.at) else tracker.onRemoved(e.n.key, e.at)
        }
        ticksUntil(picked.last().at + 60 * 60 * 1000L)
        return out.map { Call(it.direction, it.contact, it.durationSec, it.isGroup) }
    }

    @Test fun logIsParsed() {
        assertEquals(102, events.size)
    }

    @Test fun combinedMissedNotificationIsClassifiedAsCombined() {
        val combined = events.single { it.posted && it.n.title == "2 missed voice calls" }.n
        assertEquals(WaCallKind.COMBINED_MISSED, WhatsAppCallRules.classify(combined))
        // Same contact, count in the text ("2 missed calls"): an ordinary missed notification.
        val sreehari = events.single { it.posted && it.n.text == "2 missed calls" }.n
        assertEquals(WaCallKind.MISSED, WhatsAppCallRules.classify(sreehari))
    }

    @Test fun groupIgnoreOpenIsRingingAndEveryGroupLineIsMarked() {
        val group = events.filter { it.n.title == GROUP }
        assertTrue(group.all { WhatsAppCallRules.isGroupCall(it.n) })
        assertTrue(events.filter { it.n.title != GROUP }.none { WhatsAppCallRules.isGroupCall(it.n) })
        val ignoreOpen = group.filter { it.n.actions == listOf("Ignore", "Open") }
        assertEquals(7, ignoreOpen.size)  // 14 Nov ×2, 15 Nov ×2, 17 Nov ×2 + its REMOVED
        assertTrue(ignoreOpen.all { WhatsAppCallRules.classify(it.n) == WaCallKind.RINGING })
        // "Voice call - waiting for others…" / "Ongoing group voice call" are ONGOING.
        assertTrue(group.filter { it.n.chronometer }.all { WhatsAppCallRules.classify(it.n) == WaCallKind.ONGOING })
    }

    @Test fun sreehari_voiceThenVideo_twoMissed() {
        assertEquals(
            listOf(Call("missed", "Sreehari", 0, false), Call("missed", "Sreehari", 0, false)),
            replay("2026-11-20 20:37:00", "2026-11-20 20:37:59"),
        )
    }

    @Test fun groupMissed_combinedNotificationIgnored_20Nov() {
        assertEquals(
            listOf(Call("missed", GROUP, 0, true)),
            replay("2026-11-20 22:44:00", "2026-11-20 23:59:59"),
        )
    }

    @Test fun groupIncomingMissed_ignoreOpenIsNotAnswered_17Nov() {
        assertEquals(
            listOf(Call("missed", GROUP, 0, true)),
            replay("2026-11-17 20:00:00", "2026-11-17 20:11:00"),
        )
    }

    @Test fun groupIncomingMissed_noOutgoingOrAnswered_14Nov() {
        assertEquals(
            listOf(Call("missed", GROUP, 0, true)),
            replay("2026-11-14 23:01:00", "2026-11-15 08:13:00"),
        )
    }

    @Test fun groupIncomingAnswered_15Nov() {
        // ONGOING chronometer base 21:55:49 → removed 21:56:16.138.
        assertEquals(
            listOf(Call("incoming", GROUP, 27, true)),
            replay("2026-11-15 21:55:00", "2026-11-15 21:57:00"),
        )
    }

    @Test fun mixedSequence_999_2005_ashin_19Nov() {
        val c = "999/2005/ashin"
        assertEquals(
            listOf(
                Call("outgoing", c, 10, false),  // 10:31:03 → 10:31:13.987
                Call("outgoing", c, 0, false),   // ringing, never answered
                Call("incoming", c, 1, false),   // 10:31:52 → 10:31:53.690
                Call("missed", c, 0, false),     // 10:32:03 ring, missed notification 10:32:11
                Call("incoming", c, 8, false),   // 10:33:24 → 10:33:32.791
            ),
            replay("2026-11-19 10:30:00", "2026-11-19 10:48:00"),
        )
    }

    @Test fun ashin_threeOutgoingAnswered_14Nov() {
        val c = "ashin Brdgn"
        assertEquals(
            listOf(Call("outgoing", c, 25, false), Call("outgoing", c, 25, false), Call("outgoing", c, 650, false)),
            replay("2026-11-14 11:09:00", "2026-11-14 11:33:00"),
        )
    }

    @Test fun wholeLog() {
        assertEquals(
            listOf(
                Call("outgoing", "ashin Brdgn", 25, false),
                Call("outgoing", "ashin Brdgn", 25, false),
                Call("outgoing", "ashin Brdgn", 650, false),
                Call("missed", "Basith Bridgeon", 0, false),
                Call("missed", GROUP, 0, true),
                Call("incoming", GROUP, 27, true),
                Call("incoming", "Athul Sir Director", 20, false),
                Call("missed", "Athul Sir Director", 0, false),
                Call("missed", "Sreehari", 0, false),
                Call("missed", GROUP, 0, true),
                Call("outgoing", "ashin Brdgn", 15, false),
                Call("outgoing", "999/2005/ashin", 10, false),
                Call("outgoing", "999/2005/ashin", 0, false),
                Call("incoming", "999/2005/ashin", 1, false),
                Call("missed", "999/2005/ashin", 0, false),
                Call("incoming", "999/2005/ashin", 8, false),
                Call("outgoing", "Basith Bridgeon", 0, false),
                Call("outgoing", "Ashin Brdgn", 7, false),
                Call("outgoing", "Ashin Brdgn", 0, false),
                Call("missed", "Sreehari", 0, false),
                Call("missed", "Sreehari", 0, false),
                Call("missed", GROUP, 0, true),
            ),
            replay(),
        )
    }
}
