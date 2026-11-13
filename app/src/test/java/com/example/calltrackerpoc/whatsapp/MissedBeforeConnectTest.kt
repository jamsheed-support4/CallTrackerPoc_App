package com.example.calltrackerpoc.whatsapp

import com.example.calltrackerpoc.ConnectPlan
import com.example.calltrackerpoc.whatsapp.WaFixtures.MemoryStore
import com.example.calltrackerpoc.whatsapp.WaFixtures.T0
import com.example.calltrackerpoc.whatsapp.WaFixtures.missed
import com.example.calltrackerpoc.whatsapp.WaFixtures.ongoing
import com.example.calltrackerpoc.whatsapp.WhatsAppCallTracker.Companion.MARK_TTL_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Missed-call notifications from before the phone connected are not recorded. */
class MissedBeforeConnectTest {

    private var connectedAt: Long? = null
    private val tracker = WhatsAppCallTracker(MemoryStore()) { connectedAt }
    private val done = mutableListOf<CompletedCall>()

    private fun sec(s: Long) = T0 + s * 1000
    private fun posted(n: WaNotification, at: Long) { done += tracker.onPosted(n, at) }

    @Test fun missedBeforeConnect_isIgnored() {
        connectedAt = sec(100)
        posted(missed(whenMillis = sec(40)), sec(105))
        assertTrue("records: $done", done.isEmpty())
    }

    @Test fun missedAfterConnect_isQueued() {
        connectedAt = sec(100)
        posted(missed(whenMillis = sec(150)), sec(155))
        assertEquals(1, done.size)
        assertEquals("missed", done.single().direction)
        assertEquals(sec(150), done.single().startedAt)
    }

    @Test fun missedAtConnectInstant_isQueued() {
        connectedAt = sec(100)
        posted(missed(whenMillis = sec(100)), sec(101))
        assertEquals(1, done.size)
    }

    @Test fun neverConnected_onlyThe24HourRuleApplies() {
        connectedAt = null
        posted(missed(key = "old", title = "Bob", whenMillis = sec(0)), sec(0) + MARK_TTL_MS + 1)
        posted(missed(key = "new", whenMillis = sec(10)), sec(20))
        assertEquals(listOf("Alice"), done.map { it.contact })
    }

    @Test fun after24Hours_stillIgnoredEvenIfAfterConnect() {
        connectedAt = sec(0)
        posted(missed(whenMillis = sec(10)), sec(10) + MARK_TTL_MS + 1)
        assertTrue(done.isEmpty())
    }

    @Test fun sameAgentReconnect_resetsConnectedAt() {
        val first = ConnectPlan.of(lastAgent = null, userId = "a1", hasMarker = false, now = sec(100))
        val again = ConnectPlan.of(lastAgent = "a1", userId = "a1", hasMarker = true, now = sec(500))
        assertEquals(ConnectPlan.Kind.NO_MARKER, first.kind)
        assertEquals(ConnectPlan.Kind.SAME_AGENT, again.kind)
        assertEquals(sec(500), again.connectedAt)

        // A call missed between the two connects is counted before the reconnect...
        connectedAt = first.connectedAt
        posted(missed(key = "bob", title = "Bob", whenMillis = sec(300)), sec(310))
        assertEquals(listOf("Bob"), done.map { it.contact })

        // ...but once reconnected, a missed call from before the new connect time is ignored.
        connectedAt = again.connectedAt
        posted(missed(key = "carol", title = "Carol", whenMillis = sec(400)), sec(510))
        posted(missed(key = "dave", title = "Dave", whenMillis = sec(520)), sec(525))
        assertEquals(listOf("Bob", "Dave"), done.map { it.contact })
    }

    @Test fun answeredCallInProgressAtConnect_isStillTracked() {
        // Only missed notifications are cut off; a call already connected when we connect is kept.
        connectedAt = sec(1000)
        posted(ongoing(whenMillis = sec(990)), sec(1000))
        done += tracker.onRemoved("call", sec(1060))
        assertEquals(listOf("unknown"), done.map { it.direction })
        assertEquals(70L, done.single().durationSec)
    }

    @Test fun everyConnectKind_storesConnectTime() {
        val changed = ConnectPlan.of(lastAgent = "a1", userId = "a2", hasMarker = true, now = sec(1))
        val reinstall = ConnectPlan.of(lastAgent = null, userId = "a1", hasMarker = false, now = sec(2))
        val sameNoMarker = ConnectPlan.of(lastAgent = "a1", userId = "a1", hasMarker = false, now = sec(3))
        assertEquals(ConnectPlan.Kind.AGENT_CHANGED, changed.kind)
        assertEquals(ConnectPlan.Kind.NO_MARKER, reinstall.kind)
        assertEquals(ConnectPlan.Kind.NO_MARKER, sameNoMarker.kind)
        assertEquals(listOf(sec(1), sec(2), sec(3)), listOf(changed, reinstall, sameNoMarker).map { it.connectedAt })
    }
}
