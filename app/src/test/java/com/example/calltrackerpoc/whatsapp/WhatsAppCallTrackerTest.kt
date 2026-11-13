package com.example.calltrackerpoc.whatsapp

import com.example.calltrackerpoc.whatsapp.WaFixtures.MemoryStore
import com.example.calltrackerpoc.whatsapp.WaFixtures.T0
import com.example.calltrackerpoc.whatsapp.WaFixtures.WA
import com.example.calltrackerpoc.whatsapp.WaFixtures.message
import com.example.calltrackerpoc.whatsapp.WaFixtures.missed
import com.example.calltrackerpoc.whatsapp.WaFixtures.ongoing
import com.example.calltrackerpoc.whatsapp.WaFixtures.outgoing
import com.example.calltrackerpoc.whatsapp.WaFixtures.ringing
import com.example.calltrackerpoc.whatsapp.WhatsAppCallTracker.Companion.GRACE_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WhatsAppCallTrackerTest {

    private val store = MemoryStore()
    private val tracker = WhatsAppCallTracker(store)
    private val done = mutableListOf<CompletedCall>()

    private fun posted(n: WaNotification, at: Long) { done += tracker.onPosted(n, at) }
    private fun removed(key: String, at: Long) { done += tracker.onRemoved(key, at) }
    private fun tick(at: Long) { done += tracker.onTick(at) }
    private fun sec(s: Long) = T0 + s * 1000

    private fun assertOne(direction: String, startedAt: Long, durationSec: Long, contact: String = "Alice") {
        assertEquals("records: $done", 1, done.size)
        val c = done.single()
        assertEquals(direction, c.direction)
        assertEquals(startedAt, c.startedAt)
        assertEquals(durationSec, c.durationSec)
        assertEquals(contact, c.contact)
        assertEquals(WA, c.pkg)
    }

    @Test fun incomingAnswered_separateNotifications() {
        posted(ringing(key = "ring"), sec(0))
        posted(ongoing(key = "ongoing", whenMillis = sec(8)), sec(8))
        removed("ring", sec(8))
        assertTrue(done.isEmpty())
        removed("ongoing", sec(68))
        assertOne("incoming", sec(0), 60)
        assertTrue(store.state.active.isEmpty())
    }

    @Test fun incomingAnswered_ringingRemovedBeforeOngoingPosted() {
        posted(ringing(key = "ring"), sec(0))
        removed("ring", sec(8))
        posted(ongoing(key = "ongoing", whenMillis = sec(9)), sec(9))
        tick(sec(20))  // past the grace period: must NOT become missed
        assertTrue(done.isEmpty())
        removed("ongoing", sec(39))
        assertOne("incoming", sec(0), 30)
    }

    @Test fun incomingAnswered_sameKeyUpdated() {
        posted(ringing(), sec(0))
        posted(ongoing(whenMillis = sec(5)), sec(5))
        removed("call", sec(125))
        assertOne("incoming", sec(0), 120)
    }

    @Test fun incomingAnswered_hangUpOnlyWithoutChronometer() {
        posted(ringing(), sec(0))
        posted(outgoing(text = ""), sec(4))  // hang-up only, no chronometer
        removed("call", sec(14))
        assertOne("incoming", sec(0), 10)
    }

    @Test fun incomingMissed_thenMissedNotification() {
        posted(ringing(), sec(0))
        removed("call", sec(30))
        assertTrue(done.isEmpty())  // waiting in case "ongoing" follows
        tick(sec(30) + GRACE_MS)
        assertOne("missed", sec(0), 0)
        // WhatsApp's own missed notification for the same call is not counted again.
        posted(missed(whenMillis = sec(1)), sec(36))
        posted(missed(whenMillis = sec(1)), sec(40))
        assertEquals(1, done.size)
    }

    @Test fun incomingMissed_missedNotificationConfirmsBeforeGraceEnds() {
        posted(ringing(), sec(0))
        removed("call", sec(30))
        posted(missed(whenMillis = sec(0)), sec(31))
        tick(sec(60))
        assertOne("missed", sec(0), 0)
    }

    @Test fun incomingDeclined() {
        posted(ringing(), sec(0))
        removed("call", sec(3))
        tick(sec(3) + GRACE_MS - 1)
        assertTrue(done.isEmpty())
        tick(sec(3) + GRACE_MS)
        assertOne("missed", sec(0), 0)
    }

    @Test fun outgoingAnswered() {
        posted(outgoing(), sec(0))
        posted(outgoing(text = "Ringing…"), sec(2))
        posted(ongoing(whenMillis = sec(10)), sec(10))
        removed("call", sec(70))
        assertOne("outgoing", sec(0), 60)
    }

    @Test fun outgoingNotAnswered() {
        posted(outgoing(), sec(0))
        posted(outgoing(text = "Ringing…"), sec(2))
        removed("call", sec(30))
        assertOne("outgoing", sec(0), 0)
    }

    @Test fun twoCallsBackToBack() {
        posted(ringing(title = "Alice"), sec(0))
        posted(ongoing(title = "Alice", whenMillis = sec(5)), sec(5))
        removed("call", sec(65))
        posted(outgoing(title = "Alice"), sec(66))
        posted(ongoing(title = "Alice", whenMillis = sec(70)), sec(70))
        removed("call", sec(100))
        assertEquals(2, done.size)
        assertEquals("incoming", done[0].direction)
        assertEquals(60, done[0].durationSec)
        assertEquals("outgoing", done[1].direction)
        assertEquals(30, done[1].durationSec)
        assertNotEquals(done[0].clientKey, done[1].clientKey)
    }

    @Test fun reusedKeyForADifferentContactEndsThePreviousCall() {
        posted(outgoing(title = "Alice"), sec(0))
        posted(ringing(title = "Bob"), sec(20))  // same key, Alice's notification never removed
        assertEquals(1, done.size)
        assertEquals("outgoing", done[0].direction)
        assertEquals(1, store.state.active.size)
        assertEquals("Bob", store.state.active.single().contact)
    }

    @Test fun processRestartMidCall() {
        posted(ringing(), sec(0))
        posted(ongoing(whenMillis = sec(6)), sec(6))
        // Process dies: a new tracker over the same persisted state carries on.
        val restarted = WhatsAppCallTracker(store)
        val out = restarted.onRemoved("call", sec(96))
        assertEquals(1, out.size)
        assertEquals("incoming", out[0].direction)
        assertEquals(sec(0), out[0].startedAt)
        assertEquals(90, out[0].durationSec)
        assertEquals(WhatsAppCallTracker.clientKey(WA, "Alice", sec(0)), out[0].clientKey)
    }

    @Test fun restartWhileListenerWasDown_reconcileEndsTheCall() {
        posted(outgoing(), sec(0))
        posted(ongoing(whenMillis = sec(10)), sec(10))
        val restarted = WhatsAppCallTracker(store)
        val out = restarted.reconcile(liveKeys = emptySet(), now = sec(50))
        assertEquals(1, out.size)
        assertEquals("outgoing", out[0].direction)
        assertEquals(40, out[0].durationSec)
    }

    @Test fun groupedMissedSummaryRepostedIsNotDoubleCounted() {
        // Listener saw no ringing (e.g. phone was asleep): only missed notifications.
        val summary = missed(key = "summary", title = "WhatsApp", whenMillis = sec(0), text = "3 missed voice calls", summary = true)
        posted(summary, sec(100))
        posted(summary, sec(200))
        assertTrue(done.isEmpty())

        val alice = missed(key = "alice", title = "Alice (2)", whenMillis = sec(10), text = "2 missed voice calls")
        posted(alice, sec(100))
        posted(alice, sec(200))  // re-posted with the same time
        posted(missed(key = "bob", title = "Bob", whenMillis = sec(20)), sec(100))
        posted(missed(key = "bob", title = "Bob", whenMillis = sec(20)), sec(300))
        assertEquals(2, done.size)
        assertEquals(listOf("Alice", "Bob"), done.map { it.contact })
        assertTrue(done.all { it.direction == "missed" && it.durationSec == 0L })
    }

    @Test fun missedNotificationsOlderThanADayAreIgnored() {
        posted(missed(whenMillis = sec(0)), sec(0) + WhatsAppCallTracker.MARK_TTL_MS + 1)
        assertTrue(done.isEmpty())
    }

    @Test fun messageNotificationsChangeNothing() {
        posted(message(), sec(0))
        removed("msg", sec(1))
        assertTrue(done.isEmpty())
        assertEquals(TrackerState(), store.state)
    }

    @Test fun connectedWhenFirstSeenIsUnknownDirection() {
        posted(ongoing(whenMillis = sec(0)), sec(30))  // chronometer started 30 s before we saw it
        removed("call", sec(90))
        assertOne("unknown", sec(0), 90)
    }

    @Test fun clientKeyIsStablePerSecond() {
        val a = WhatsAppCallTracker.clientKey(WA, "Alice", sec(10))
        assertEquals(a, WhatsAppCallTracker.clientKey(WA, "Alice", sec(10) + 999))
        assertNotEquals(a, WhatsAppCallTracker.clientKey(WA, "Alice", sec(11)))
        assertNotEquals(a, WhatsAppCallTracker.clientKey(WA, "Bob", sec(10)))
        assertEquals(32, a.length)
    }
}
