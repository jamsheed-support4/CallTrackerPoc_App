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
)

/** A Cube WhatsApp recording found in the folder. */
data class CubeFileSeen(
    val name: String,
    val lastModified: Long,
    val size: Long,
    val parsed: CubeFile,
)

sealed interface CubeDecision {
    /** Upload the file to this WhatsApp call. */
    data class Attach(val clientKey: String) : CubeDecision
    /** No notification call matched in time: create a Cube-only call for it. */
    data object Fallback : CubeDecision
    /** No match yet; the notification call may still arrive. */
    data object Wait : CubeDecision
}

/**
 * Pairs Cube ACR WhatsApp recordings with WhatsApp calls from the notification
 * listener. Pure Kotlin, so every rule is unit-tested.
 */
object CubeMatcher {

    /** Cube's timestamp must be this close to the call's connect (or start) time. */
    const val MATCH_WINDOW_MS = 2 * 60_000L
    /** A file modified more recently than this may still be written. */
    const val SETTLE_MS = 30_000L
    /** Unmatched this long after the file was last written: the notification call isn't coming. */
    const val FALLBACK_AFTER_MS = 5 * 60_000L
    /** Files older than this are never looked at (matches the 7-day call history). */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    /**
     * What to do with each new file, oldest first. A call takes at most one file:
     * once a file is attached to a call, later files in the same run skip it.
     *
     * Skipped entirely (not returned): files of other apps, files already in
     * [processed], files from before [since] (recording switched on / agent
     * changed) or older than [MAX_AGE_MS], and files still being written.
     */
    fun plan(
        files: List<CubeFileSeen>,
        calls: List<WaCallCandidate>,
        processed: Set<String>,
        since: Long,
        now: Long,
    ): List<Pair<CubeFileSeen, CubeDecision>> {
        val taken = calls.filter { it.hasRecording }.map { it.clientKey }.toMutableSet()
        return files
            .asSequence()
            .filter { isWhatsApp(it.parsed.app) }
            .filter { it.name !in processed }
            .filter { it.parsed.startedAt >= since && it.parsed.startedAt >= now - MAX_AGE_MS }
            .filter { it.size > 0 && now - it.lastModified >= SETTLE_MS }
            .sortedBy { it.parsed.startedAt }
            .map { file ->
                val call = findCall(file.parsed, calls.filter { it.clientKey !in taken })
                val decision = when {
                    call != null -> CubeDecision.Attach(call.clientKey).also { taken += call.clientKey }
                    now - file.lastModified >= FALLBACK_AFTER_MS -> CubeDecision.Fallback
                    else -> CubeDecision.Wait
                }
                file to decision
            }
            .toList()
    }

    /**
     * The answered WhatsApp call this recording belongs to: same contact, connect
     * (or start) time within [MATCH_WINDOW_MS] of Cube's timestamp, no recording yet,
     * not missed. Closest time wins.
     */
    fun findCall(file: CubeFile, calls: List<WaCallCandidate>): WaCallCandidate? {
        if (!isWhatsApp(file.app)) return null  // phone_ and other files never go to a WhatsApp call
        return calls
            .filter { !it.hasRecording && isAnswered(it) }
            .filter { sameContact(file, it) }
            .map { it to abs((it.connectedAt ?: it.startedAt) - file.startedAt) }
            .filter { (_, diff) -> diff <= MATCH_WINDOW_MS }
            .minByOrNull { (_, diff) -> diff }
            ?.first
    }

    fun isWhatsApp(app: CubeApp) = app == CubeApp.WHATSAPP || app == CubeApp.WHATSAPP_BUSINESS

    /** Missed and never-answered calls have no recording. */
    private fun isAnswered(c: WaCallCandidate) = c.direction != "missed" && c.durationSec > 0

    private fun sameContact(file: CubeFile, call: WaCallCandidate): Boolean {
        file.contactName?.let { name -> if (sameName(name, call.contact)) return true }
        file.phoneRaw?.let { number ->
            if (sameNumber(number, call.contact)) return true
            if (call.phone != null && sameNumber(number, call.phone)) return true
        }
        return false
    }

    /** Case-insensitive, trimmed, runs of spaces collapsed; numbers compare by their last 10 digits. */
    fun sameName(a: String, b: String): Boolean {
        if (WhatsAppCallRules.looksLikePhoneNumber(a) && WhatsAppCallRules.looksLikePhoneNumber(b)) {
            return sameNumber(a, b)
        }
        return normalize(a).isNotEmpty() && normalize(a) == normalize(b)
    }

    private fun sameNumber(a: String, b: String): Boolean {
        if (!WhatsAppCallRules.looksLikePhoneNumber(a) || !WhatsAppCallRules.looksLikePhoneNumber(b)) return false
        return a.filter(Char::isDigit).takeLast(10) == b.filter(Char::isDigit).takeLast(10)
    }

    private fun normalize(s: String) = s.trim().replace(Regex("\\s+"), " ").lowercase()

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
