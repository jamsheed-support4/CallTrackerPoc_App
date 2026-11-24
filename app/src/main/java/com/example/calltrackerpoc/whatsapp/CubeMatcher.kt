package com.example.calltrackerpoc.whatsapp

import com.example.calltrackerpoc.CubeApp
import com.example.calltrackerpoc.CubeFile
import java.security.MessageDigest
import kotlin.math.abs

/** A WhatsApp call from the local history / queue, as the matcher sees it. */
data class WaCallCandidate(
    val clientKey: String,
    val contact: String,
    val phone: String?,
    val direction: String,
    val startedAt: Long,
    /** Null for calls queued before connect times were stored: [startedAt] is used. */
    val connectedAt: Long?,
    val durationSec: Long,
    /** A Cube recording is already attached (or this is a Cube-only call). */
    val hasRecording: Boolean,
    /** Made from a Cube file (no notification call): never matched to other files. */
    val cubeOnly: Boolean = false,
) {
    /** Connect time, or start for older calls without one. */
    val from: Long get() = connectedAt ?: startedAt
    /** Hang-up time: duration is counted from connect. */
    val endedAt: Long get() = from + durationSec * 1000
}

/** A WhatsApp call the tracker still has in progress (ringing or connected): no history entry yet. */
data class WaCallInProgress(
    val contact: String,
    val startedAt: Long,
    val connectedAt: Long?,
)

/** A Cube WhatsApp recording found in the folder. */
data class CubeFileSeen(
    val name: String,
    val lastModified: Long,
    val size: Long,
    val parsed: CubeFile,
    /** Audio length from the file's metadata; null = unknown (write time is used instead). */
    val durationMs: Long? = null,
) {
    /** Audio length, or how long Cube was writing it when the metadata can't be read. */
    val audioMs: Long get() = durationMs ?: (lastModified - parsed.startedAt).coerceAtLeast(0)
    /** Readable, non-zero audio length: only such a file is ever attached to an answered call. */
    val hasAudio: Boolean get() = (durationMs ?: 0) > 0
}

/**
 * How a not-yet-handled Cube file's size was seen to change across sync runs
 * (stored in cube.json). [changedAt]: when its size was last seen to change;
 * null = never seen changing. [noted]: "Cube still recording" already logged.
 */
data class CubeGrowth(val size: Long, val changedAt: Long? = null, val noted: Boolean = false)

sealed interface CubeDecision {
    /**
     * Upload the file to this answered WhatsApp call. [stuck]: Cube was still
     * writing it [CubeMatcher.STUCK_AFTER_MS] after the call ended.
     */
    data class Attach(val clientKey: String, val stuck: Boolean = false) : CubeDecision
    /**
     * Another (longer) file of this call is attached, or will be: handled, never
     * uploaded, never a Cube-only call.
     */
    data class Fragment(val clientKey: String) : CubeDecision
    /**
     * Cube recorded the ringing of this missed or unanswered (0 s) call: handled,
     * never uploaded, never a Cube-only call.
     */
    data class Unanswered(val clientKey: String) : CubeDecision
    /**
     * Matched this missed or unanswered call, but too long to be its ringing
     * (> [CubeMatcher.MAX_RINGING_MS], e.g. Cube stuck recording): never discarded,
     * uploaded as a Cube-only call like [Fallback].
     */
    data class LongOnUnanswered(val clientKey: String) : CubeDecision
    /**
     * Belongs to this answered call but has no audio (0 s or unreadable length):
     * handled, never uploaded, never a Cube-only call.
     */
    data class Empty(val clientKey: String) : CubeDecision
    /**
     * Matched this answered call, but Cube is still writing it
     * [CubeMatcher.STUCK_AFTER_MS] after the call ended: wait until it stops
     * growing, at most until [CubeMatcher.MAX_STUCK_MS] after the call ended.
     */
    data class StillRecording(val clientKey: String) : CubeDecision
    /** No notification call matched in time: create a Cube-only call for it (metadata only, no audio). */
    data object Fallback : CubeDecision
    /** No match yet; the notification call may still arrive. */
    data object Wait : CubeDecision
    /**
     * The tracker has a call with this contact in progress: decide once it ends
     * (its end queues a sync, so no polling is needed).
     */
    data object WaitForCall : CubeDecision
}

/**
 * Pairs Cube ACR WhatsApp recordings with WhatsApp calls from the notification
 * listener. Pure Kotlin, so every rule is unit-tested.
 */
object CubeMatcher {

    /** Cube's timestamp may lie at most this long after the call's hang-up. */
    const val MATCH_WINDOW_MS = 2 * 60_000L
    /**
     * ...and at most this long before the call's start (same rule as the backend):
     * a rejected attempt's file 46 s before a later answered call is not that call's.
     */
    const val EARLY_WINDOW_MS = 15_000L
    /**
     * A file matched to a missed / unanswered call is discarded as its ringing only up
     * to this length (same rule as the backend); longer ones become Cube-only calls.
     */
    const val MAX_RINGING_MS = 90_000L
    /** A file modified more recently than this may still be written. */
    const val SETTLE_MS = 30_000L
    /** Still growing this long after its call ended: Cube is stuck recording. */
    const val STUCK_AFTER_MS = 2 * 60_000L
    /** A stuck file counts as finished once its size hasn't changed for this long. */
    const val STABLE_MS = 60_000L
    /** ...or at the latest this long after its call ended: uploaded anyway (the server trims). */
    const val MAX_STUCK_MS = 30 * 60_000L
    /** Unmatched this long after the file was last written: the notification call isn't coming. */
    const val FALLBACK_AFTER_MS = 5 * 60_000L
    /** Files older than this are never looked at (matches the 7-day call history). */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
    /**
     * An in-progress call older than this is treated as stuck tracker state and
     * no longer holds back Cube-only calls.
     */
    const val MAX_IN_PROGRESS_MS = 6L * 60 * 60 * 1000

    /**
     * What to do with each new file, oldest first.
     *
     * - The tracker has a call with the file's contact in progress → [CubeDecision.WaitForCall]:
     *   the call has no history entry until it ends, and Cube may split it into several files.
     * - Each file goes to the call it lies in (see [findCall]). A call takes one file:
     *   the longest of those with audio ([CubeFileSeen.hasAudio]); its other files are
     *   [CubeDecision.Fragment]s, as are files of a call that already has a recording.
     *   Files without audio are [CubeDecision.Empty], never attached. While another
     *   file of that call is still being written, the call's files wait.
     * - No answered call, but a missed or unanswered (0 s) call with that contact
     *   at that time → [CubeDecision.Unanswered] (Cube recorded the ringing) when at most
     *   [MAX_RINGING_MS] long; longer → [CubeDecision.Wait], then
     *   [CubeDecision.LongOnUnanswered] after [FALLBACK_AFTER_MS] (a Cube-only call, no audio).
     * - No call at all → [CubeDecision.Wait], then [CubeDecision.Fallback] after [FALLBACK_AFTER_MS].
     * - Stuck Cube: a file of an answered call still changing [STUCK_AFTER_MS] after the
     *   call ended is [CubeDecision.StillRecording] until its size hasn't changed for
     *   [STABLE_MS]; from [MAX_STUCK_MS] after the call ended it's used even if still
     *   growing (and even when its length can't be read). Its Attach is then marked stuck.
     *
     * Skipped entirely (not returned): files of other apps, files already in
     * [processed], files from before [since] (recording switched on / agent
     * changed) or older than [MAX_AGE_MS], and files still being written (other
     * than [CubeDecision.StillRecording]). [growth]: size changes seen on earlier runs ([observe]).
     */
    fun plan(
        files: List<CubeFileSeen>,
        calls: List<WaCallCandidate>,
        processed: Set<String>,
        since: Long,
        now: Long,
        inProgress: List<WaCallInProgress> = emptyList(),
        growth: Map<String, CubeGrowth> = emptyMap(),
    ): List<Pair<CubeFileSeen, CubeDecision>> {
        val fresh = files.filter { isFresh(it, processed, since, now) }.sortedBy { it.parsed.startedAt }
        fun lastChange(f: CubeFileSeen) = maxOf(f.lastModified, growth[f.name]?.changedAt ?: Long.MIN_VALUE)

        val decisions = mutableMapOf<String, CubeDecision>()
        val ready = mutableListOf<CubeFileSeen>()
        val writing = mutableListOf<CubeFileSeen>()
        val stuck = mutableSetOf<String>()
        val forced = mutableSetOf<String>()
        for (f in fresh) {
            val stuckOn = findCall(f.parsed, calls)?.takeIf { lastChange(f) > it.endedAt + STUCK_AFTER_MS }
            val settled = when {
                stuckOn != null && now >= stuckOn.endedAt + MAX_STUCK_MS -> { forced += f.name; true }
                stuckOn != null -> now - lastChange(f) >= STABLE_MS
                else -> now - lastChange(f) >= SETTLE_MS
            }
            when {
                !settled -> {
                    writing += f
                    if (stuckOn != null && !duringCallInProgress(f.parsed, inProgress, now)) {
                        decisions[f.name] = CubeDecision.StillRecording(stuckOn.clientKey)
                    }
                }
                f.size > 0 -> {
                    if (stuckOn != null) stuck += f.name
                    ready += f
                }
            }
        }

        val byCall = linkedMapOf<String, MutableList<CubeFileSeen>>()
        for (f in ready) {
            if (duringCallInProgress(f.parsed, inProgress, now)) {
                decisions[f.name] = CubeDecision.WaitForCall
                continue
            }
            val call = findCall(f.parsed, calls)
            when {
                call == null -> {
                    val unanswered = findUnanswered(f.parsed, calls)
                    decisions[f.name] = when {
                        unanswered != null && f.audioMs <= MAX_RINGING_MS -> CubeDecision.Unanswered(unanswered.clientKey)
                        now - f.lastModified < FALLBACK_AFTER_MS -> CubeDecision.Wait
                        unanswered != null -> CubeDecision.LongOnUnanswered(unanswered.clientKey)
                        else -> CubeDecision.Fallback
                    }
                }
                call.hasRecording -> decisions[f.name] = CubeDecision.Fragment(call.clientKey)
                else -> byCall.getOrPut(call.clientKey) { mutableListOf() } += f
            }
        }
        for ((key, group) in byCall) {
            // Another file of this call is still being written: it may be the longest.
            if (writing.any { findCall(it.parsed, calls)?.clientKey == key }) {
                group.forEach { decisions[it.name] = CubeDecision.Wait }
                continue
            }
            // A stuck file used at the 30-minute limit may still be written: its length can't be read yet.
            val longest = group.filter { it.hasAudio || it.name in forced }
                .maxWithOrNull(compareBy<CubeFileSeen> { it.audioMs }.thenBy { it.size })
            group.forEach {
                decisions[it.name] = when {
                    it === longest -> CubeDecision.Attach(key, stuck = it.name in stuck)
                    !it.hasAudio && it.name !in forced -> CubeDecision.Empty(key)
                    else -> CubeDecision.Fragment(key)
                }
            }
        }
        return fresh.mapNotNull { f -> decisions[f.name]?.let { f to it } }
    }

    private fun isFresh(f: CubeFileSeen, processed: Set<String>, since: Long, now: Long) =
        isWhatsApp(f.parsed.app) && f.name !in processed &&
            f.parsed.startedAt >= since && f.parsed.startedAt >= now - MAX_AGE_MS

    /**
     * Size observations for the files [plan] looks at, updated with this run's sizes:
     * a size different from last run's records [now] as its last change. Files no
     * longer there or already handled are dropped.
     */
    fun observe(
        files: List<CubeFileSeen>,
        previous: Map<String, CubeGrowth>,
        processed: Set<String>,
        since: Long,
        now: Long,
    ): Map<String, CubeGrowth> =
        files.filter { isFresh(it, processed, since, now) }.associate { f ->
            val p = previous[f.name]
            f.name to when {
                p == null -> CubeGrowth(f.size)
                p.size != f.size -> p.copy(size = f.size, changedAt = now)
                else -> p
            }
        }

    /**
     * The answered notification call this recording belongs to: same contact, and
     * Cube's timestamp between the call's start and its hang-up, at most
     * [EARLY_WINDOW_MS] before the start or [MATCH_WINDOW_MS] after the hang-up.
     * A call that contains the timestamp beats one
     * that only comes close; then the nearest connect time wins. The call may
     * already have a recording (the file is then a fragment). Cube-only calls are
     * never returned.
     */
    fun findCall(file: CubeFile, calls: List<WaCallCandidate>): WaCallCandidate? =
        nearest(file, calls.filter { isAnswered(it) })

    /**
     * The missed or unanswered (0 s) call whose ringing Cube recorded: same contact,
     * Cube's timestamp at most [EARLY_WINDOW_MS] before the call's start or
     * [MATCH_WINDOW_MS] after it. Only asked
     * when no answered call matched ([findCall] wins).
     */
    fun findUnanswered(file: CubeFile, calls: List<WaCallCandidate>): WaCallCandidate? =
        nearest(file, calls.filter { !isAnswered(it) })

    private fun nearest(file: CubeFile, calls: List<WaCallCandidate>): WaCallCandidate? {
        if (!isWhatsApp(file.app)) return null  // phone_ and other files never go to a WhatsApp call
        val at = file.startedAt
        return calls
            .filter { !it.cubeOnly }
            .filter { sameContact(file, it.contact, it.phone) }
            .mapNotNull { c ->
                // Start = ring / dial start (the backend's started_at), never after connect.
                val start = minOf(c.startedAt, c.from)
                val gap = when {
                    at < start -> (start - at).takeIf { it <= EARLY_WINDOW_MS }
                    at > c.endedAt -> (at - c.endedAt).takeIf { it <= MATCH_WINDOW_MS }
                    else -> 0L
                } ?: return@mapNotNull null
                Triple(c, gap, abs(c.from - at))
            }
            .minWithOrNull(compareBy<Triple<WaCallCandidate, Long, Long>> { it.second }.thenBy { it.third })
            ?.first
    }

    /** The tracker has a call with this contact in progress that the file could belong to. */
    private fun duringCallInProgress(file: CubeFile, inProgress: List<WaCallInProgress>, now: Long) =
        inProgress.any {
            now - it.startedAt <= MAX_IN_PROGRESS_MS &&
                file.startedAt >= it.startedAt - EARLY_WINDOW_MS &&
                sameContact(file, it.contact, null)
        }

    fun isWhatsApp(app: CubeApp) = app == CubeApp.WHATSAPP || app == CubeApp.WHATSAPP_BUSINESS

    /** Missed and never-answered calls have no recording. */
    fun isAnswered(c: WaCallCandidate) = c.direction != "missed" && c.durationSec > 0

    private fun sameContact(file: CubeFile, contact: String, phone: String?): Boolean {
        file.contactName?.let { name -> if (sameName(name, contact)) return true }
        file.phoneRaw?.let { number ->
            if (sameNumber(number, contact)) return true
            if (phone != null && sameNumber(number, phone)) return true
        }
        return false
    }

    /**
     * Names compare by [ContactNames.key] (case, punctuation, `/` vs `_`, spaces and
     * emoji ignored); numbers compare by their last 10 digits.
     */
    fun sameName(a: String, b: String): Boolean {
        if (WhatsAppCallRules.looksLikePhoneNumber(a) && WhatsAppCallRules.looksLikePhoneNumber(b)) {
            return sameNumber(a, b)
        }
        return ContactNames.same(a, b)
    }

    private fun sameNumber(a: String, b: String): Boolean {
        if (!WhatsAppCallRules.looksLikePhoneNumber(a) || !WhatsAppCallRules.looksLikePhoneNumber(b)) return false
        return a.filter(Char::isDigit).takeLast(10) == b.filter(Char::isDigit).takeLast(10)
    }

    /** Stable client_key for a Cube-only call: the same file always gives the same key. */
    fun fallbackClientKey(fileName: String, size: Long): String {
        val digest = MessageDigest.getInstance("SHA-256").digest("cube|$fileName|$size".toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }.take(32)
    }

    /** "WhatsApp notifications may be off": this many counted fallbacks within [SUSPECT_WINDOW_MS]. */
    const val SUSPECT_FALLBACKS = 2
    const val SUSPECT_WINDOW_MS = 24 * 60 * 60 * 1000L

    /** [fallbacks]: when each fallback was made, and whether tracking + access were on then. */
    fun notificationsSuspect(fallbacks: List<Pair<Long, Boolean>>, now: Long): Boolean =
        fallbacks.count { (at, counted) -> counted && now - at in 0..SUSPECT_WINDOW_MS } >= SUSPECT_FALLBACKS
}

/** What the upload loop does with one handled Cube file. */
sealed interface CubeUpload {
    /** Send the audio. */
    data object Upload : CubeUpload
    /** Not now, maybe later (call still queued, or tracking off / no notification access). */
    data class Hold(val reason: String) : CubeUpload
    /** Never sent: the server would withhold it (no answered notification call). */
    data class Withhold(val reason: String) : CubeUpload
    /** Never sent: file gone, server doesn't want it, or retried too long. */
    data class Drop(val reason: String) : CubeUpload
    /** Not waiting to upload (already uploaded, fragment, ringing, ...): nothing to do. */
    data object Skip : CubeUpload
}

/**
 * Whether a handled Cube WhatsApp file's audio may be sent. Only a file matched to
 * an ANSWERED notification call (duration > 0) is ever uploaded, only while
 * WhatsApp tracking is on with notification access, and only once: nothing but
 * [WhatsAppStore.RECORDING_PENDING] is sent, and a 2xx makes it uploaded.
 * Pure Kotlin, so every rule is unit-tested.
 */
object CubeUploadPolicy {

    /** A matched file that still hasn't uploaded after this long is given up. */
    const val MAX_RETRY_MS = 7L * 24 * 60 * 60 * 1000

    fun decide(
        state: String,
        firstSeen: Long,
        /** The record's call from the local history / queue; null = no longer known here. */
        call: WaCallCandidate?,
        trackingOn: Boolean,
        notificationAccess: Boolean,
        /** The call is still in the queue (not on the server yet). */
        callQueued: Boolean,
        /** need_recording_keys for the call; null = the server didn't say. */
        serverWants: Boolean?,
        fileExists: Boolean,
        now: Long,
    ): CubeUpload = when {
        state != WhatsAppStore.RECORDING_PENDING -> CubeUpload.Skip
        now - firstSeen > MAX_RETRY_MS -> CubeUpload.Drop("not uploaded within 7 days")
        call == null -> CubeUpload.Withhold("call no longer known, can't confirm it was answered")
        call.cubeOnly -> CubeUpload.Withhold("Cube-only call (no notification call)")
        !CubeMatcher.isAnswered(call) -> CubeUpload.Withhold("call was missed / unanswered")
        !trackingOn -> CubeUpload.Hold("WhatsApp tracking is off")
        !notificationAccess -> CubeUpload.Hold("no notification access")
        callQueued -> CubeUpload.Hold("call not on the server yet")
        serverWants == false -> CubeUpload.Drop("server doesn't want a recording")
        !fileExists -> CubeUpload.Drop("file is gone")
        else -> CubeUpload.Upload
    }
}
