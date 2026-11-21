package com.example.calltrackerpoc.whatsapp

import java.security.MessageDigest
import kotlin.math.abs

/** A WhatsApp call in progress. Persisted, so a process restart mid-call keeps it. */
data class ActiveCall(
    val pkg: String,
    val contact: String,
    /** "incoming", "outgoing", or "unknown" (first seen already connected). */
    val direction: String,
    /** First ring / dial seen (epoch millis). */
    val startedAt: Long,
    /** Connect time, null until the call is answered. */
    val connectedAt: Long?,
    /** Live notification keys that belong to this call. */
    val keys: Set<String>,
    /**
     * Incoming only: the ringing notification went away while not connected. The
     * call is held for [WhatsAppCallTracker.GRACE_MS] in case the "ongoing"
     * notification follows (answered); otherwise it becomes missed.
     */
    val ringEndedAt: Long? = null,
    /** A WhatsApp group call ([contact] is the group name). */
    val isGroup: Boolean = false,
)

/** A missed call already recorded, so a re-posted missed notification isn't counted twice. */
data class MissedMark(val pkg: String, val contact: String, val at: Long, val notifWhen: Long?)

data class TrackerState(
    val active: List<ActiveCall> = emptyList(),
    val missed: List<MissedMark> = emptyList(),
)

/** A finished WhatsApp call, ready to be queued for upload. */
data class CompletedCall(
    val pkg: String,
    val contact: String,
    /** "incoming", "outgoing", "missed" or "unknown" — sent as `direction`. */
    val direction: String,
    val startedAt: Long,
    val durationSec: Long,
    /** When the call connected (answered calls only), used to match Cube recordings. */
    val connectedAt: Long? = null,
    /** A WhatsApp group call ([contact] is the group name); sent as `is_group`. */
    val isGroup: Boolean = false,
) {
    val clientKey: String get() = WhatsAppCallTracker.clientKey(pkg, contact, startedAt)
}

/** Where the tracker keeps its state between events (a file on the phone, memory in tests). */
interface TrackerStore {
    fun load(): TrackerState
    fun save(state: TrackerState)
}

/**
 * State machine that turns WhatsApp call notifications into call records.
 * Every method loads the state, applies one event and saves it again, so a
 * process restart between events loses nothing. Thread-safe.
 */
class WhatsAppCallTracker(
    private val store: TrackerStore,
    /** Last successful connect (read on each event, so a reconnect applies at once); null = never. */
    private val connectedAt: () -> Long? = { null },
) {

    companion object {
        /** How long a stopped ringing notification waits for "ongoing" before it counts as missed. */
        const val GRACE_MS = 5_000L
        /** A missed notification this close to a recorded missed call is the same call. */
        const val MISSED_DEDUPE_MS = 90_000L
        /** Missed marks are kept this long; older missed notifications are ignored. */
        const val MARK_TTL_MS = 24 * 60 * 60 * 1000L
        private const val UNKNOWN_CONTACT = "Unknown"

        /** Stable id: same package + contact + start second always gives the same key. */
        fun clientKey(pkg: String, contact: String, startedAt: Long): String {
            val raw = "$pkg|$contact|${startedAt / 1000}"
            val digest = MessageDigest.getInstance("SHA-256").digest(raw.toByteArray(Charsets.UTF_8))
            return digest.joinToString("") { "%02x".format(it) }.take(32)
        }
    }

    @Synchronized
    fun onPosted(n: WaNotification, now: Long): List<CompletedCall> {
        val kind = WhatsAppCallRules.classify(n) ?: return emptyList()
        return mutate(now) { s, out -> posted(s, n, kind, WhatsAppCallRules.contactName(n), now, out) }
    }

    @Synchronized
    fun onRemoved(key: String, now: Long): List<CompletedCall> =
        mutate(now) { s, out -> removeKey(s, key, now, out) }

    /** Finalises incoming calls whose grace period ran out. */
    @Synchronized
    fun onTick(now: Long): List<CompletedCall> = mutate(now) { s, _ -> s }

    /**
     * After the listener (re)connects: keys no longer showing were removed while
     * we weren't listening, so they end now (approximate).
     */
    @Synchronized
    fun reconcile(liveKeys: Set<String>, now: Long): List<CompletedCall> = mutate(now) { s, out ->
        s.active.flatMap { it.keys }.filter { it !in liveKeys }
            .fold(s) { acc, key -> removeKey(acc, key, now, out) }
    }

    /** When the next pending call's grace period ends, or null. */
    @Synchronized
    fun nextDeadline(): Long? =
        store.load().active.mapNotNull { it.ringEndedAt?.plus(GRACE_MS) }.minOrNull()

    @Synchronized
    fun activeCount(): Int = store.load().active.size

    // ---------- internals ----------

    private fun mutate(
        now: Long,
        block: (TrackerState, MutableList<CompletedCall>) -> TrackerState,
    ): List<CompletedCall> {
        val out = mutableListOf<CompletedCall>()
        val before = store.load()
        var s = expire(before, now, out)
        s = block(s, out)
        s = expire(s, now, out)
        if (s != before) store.save(s)
        return out
    }

    private fun posted(
        s0: TrackerState,
        n: WaNotification,
        kind: WaCallKind,
        contactOrNull: String?,
        now: Long,
        out: MutableList<CompletedCall>,
    ): TrackerState {
        if (kind == WaCallKind.MISSED) return missedNotification(s0, n, contactOrNull, now, out)
        // "2 missed voice calls": every call in it is recorded from its own notifications.
        if (kind == WaCallKind.COMBINED_MISSED) return s0

        var s = s0
        // WhatsApp may reuse one notification key for every call. If this key still
        // belongs to a call with a different contact, that call has ended.
        val owner = s.active.firstOrNull { n.key in it.keys }
        val contact = contactOrNull ?: owner?.contact ?: UNKNOWN_CONTACT
        if (owner != null && owner.contact != contact) s = removeKey(s, n.key, now, out)

        val pkg = n.packageName
        val group = WhatsAppCallRules.isGroupCall(n)
        return when (kind) {
            WaCallKind.RINGING -> {
                s = finishPending(s, pkg, contact, out)  // a new ring: the previous one was missed
                val live = findLive(s, pkg, contact)
                if (live != null) s.replace(live, live.copy(keys = live.keys + n.key, isGroup = live.isGroup || group))
                else s.copy(active = s.active + ActiveCall(pkg, contact, "incoming", now, null, setOf(n.key), isGroup = group))
            }
            WaCallKind.OUTGOING -> {
                s = finishPending(s, pkg, contact, out)
                val live = findLive(s, pkg, contact)
                when {
                    live == null ->
                        s.copy(active = s.active + ActiveCall(pkg, contact, "outgoing", now, null, setOf(n.key), isGroup = group))
                    // An incoming call now showing hang-up only (not ringing) was answered.
                    // A group call is answered only by its ONGOING notification.
                    live.direction == "incoming" && live.connectedAt == null && !live.isGroup && !group ->
                        s.replace(live, live.copy(connectedAt = now, keys = live.keys + n.key))
                    else -> s.replace(live, live.copy(keys = live.keys + n.key, isGroup = live.isGroup || group))
                }
            }
            WaCallKind.ONGOING -> {
                val call = findLive(s, pkg, contact) ?: findPending(s, pkg, contact)
                if (call != null) {
                    s.replace(
                        call,
                        call.copy(
                            connectedAt = call.connectedAt ?: connectTime(n, call.startedAt, now),
                            keys = call.keys + n.key,
                            ringEndedAt = null,
                            isGroup = call.isGroup || group,
                        ),
                    )
                } else {
                    // Already connected when first seen (e.g. tracking just switched on).
                    val at = connectTime(n, null, now)
                    s.copy(active = s.active + ActiveCall(pkg, contact, "unknown", at, at, setOf(n.key), isGroup = group))
                }
            }
            else -> {
                // OTHER_CALL: keep an existing call's key, nothing else.
                val live = findLive(s, pkg, contact) ?: return s
                s.replace(live, live.copy(keys = live.keys + n.key, isGroup = live.isGroup || group))
            }
        }
    }

    private fun missedNotification(
        s: TrackerState,
        n: WaNotification,
        contact: String?,
        now: Long,
        out: MutableList<CompletedCall>,
    ): TrackerState {
        // Summaries ("3 missed voice calls" titled WhatsApp) carry no single call:
        // the ringing notifications and per-contact notifications do.
        if (n.isGroupSummary || contact == null) return s
        val pkg = n.packageName
        val at = n.whenMillis.takeIf { it > 0 } ?: now
        if (now - at > MARK_TTL_MS) return s
        // Missed before this phone connected (e.g. shown again right after connect): not this session's.
        val since = connectedAt()
        if (since != null && at < since) return s

        // A ring that just stopped: this confirms it was missed.
        val pending = findPending(s, pkg, contact)
        if (pending != null) return completeMissed(s, pending, out, notifWhen = at, group = WhatsAppCallRules.isGroupCall(n))

        // Re-posted notification, or a missed call already recorded from the ringing one.
        val seen = s.missed.any {
            it.pkg == pkg && it.contact == contact &&
                (it.notifWhen == at || abs(it.at - at) <= MISSED_DEDUPE_MS)
        }
        if (seen) return s
        // Still ringing: the ringing notification will produce the record.
        if (findLive(s, pkg, contact)?.let { it.direction == "incoming" && it.connectedAt == null } == true) return s

        out += CompletedCall(pkg, contact, "missed", at, 0, isGroup = WhatsAppCallRules.isGroupCall(n))
        return s.copy(missed = s.missed + MissedMark(pkg, contact, at, at))
    }

    private fun removeKey(s: TrackerState, key: String, now: Long, out: MutableList<CompletedCall>): TrackerState {
        val call = s.active.firstOrNull { key in it.keys } ?: return s
        val rest = call.keys - key
        if (rest.isNotEmpty()) return s.replace(call, call.copy(keys = rest))
        return when {
            call.connectedAt != null -> {
                out += CompletedCall(call.pkg, call.contact, call.direction, call.startedAt,
                    ((now - call.connectedAt) / 1000).coerceAtLeast(0), connectedAt = call.connectedAt,
                    isGroup = call.isGroup)
                s.without(call)
            }
            call.direction == "incoming" -> s.replace(call, call.copy(keys = emptySet(), ringEndedAt = now))
            else -> {
                // Outgoing never answered.
                out += CompletedCall(call.pkg, call.contact, call.direction, call.startedAt, 0, isGroup = call.isGroup)
                s.without(call)
            }
        }
    }

    private fun expire(s0: TrackerState, now: Long, out: MutableList<CompletedCall>): TrackerState {
        var s = s0
        for (call in s0.active) {
            val ended = call.ringEndedAt ?: continue
            if (now - ended >= GRACE_MS) s = completeMissed(s, call, out, notifWhen = null)
        }
        val freshMarks = s.missed.filter { now - it.at <= MARK_TTL_MS }
        return if (freshMarks.size != s.missed.size) s.copy(missed = freshMarks) else s
    }

    private fun finishPending(s: TrackerState, pkg: String, contact: String, out: MutableList<CompletedCall>): TrackerState {
        val pending = findPending(s, pkg, contact) ?: return s
        return completeMissed(s, pending, out, notifWhen = null)
    }

    private fun completeMissed(
        s: TrackerState,
        call: ActiveCall,
        out: MutableList<CompletedCall>,
        notifWhen: Long?,
        group: Boolean = false,
    ): TrackerState {
        out += CompletedCall(call.pkg, call.contact, "missed", call.startedAt, 0, isGroup = call.isGroup || group)
        return s.without(call).let {
            it.copy(missed = it.missed + MissedMark(call.pkg, call.contact, call.startedAt, notifWhen))
        }
    }

    /** Chronometer base when it's plausible for this call, else now. */
    private fun connectTime(n: WaNotification, startedAt: Long?, now: Long): Long {
        val w = n.whenMillis
        if (!n.chronometer || w <= 0 || w > now + 5_000) return now
        val earliest = startedAt?.minus(5_000) ?: (now - 6 * 60 * 60 * 1000L)
        return if (w >= earliest) minOf(w, now) else now
    }

    private fun findLive(s: TrackerState, pkg: String, contact: String) =
        s.active.firstOrNull { it.pkg == pkg && it.contact == contact && it.ringEndedAt == null }

    private fun findPending(s: TrackerState, pkg: String, contact: String) =
        s.active.firstOrNull { it.pkg == pkg && it.contact == contact && it.ringEndedAt != null }

    private fun TrackerState.replace(old: ActiveCall, new: ActiveCall) =
        copy(active = active.map { if (it === old) new else it })

    private fun TrackerState.without(call: ActiveCall) =
        copy(active = active.filter { it !== call })
}
