package com.example.calltrackerpoc.whatsapp

import android.content.Context
import android.util.AtomicFile
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Small file store for WhatsApp tracking (no database in this app):
 *  - state.json: calls in progress + recent missed marks (survives a process restart);
 *  - queue.json: finished calls waiting to be sent to /calls/batch;
 *  - history.json: recent calls for the on-screen list;
 *  - cube.json: Cube ACR recordings already handled, and what the server wants.
 * Files are written atomically. Only call metadata is stored, never message content.
 */
object WhatsAppStore {

    private const val TAG = "WhatsAppStore"
    private const val DIR = "whatsapp"
    private const val STATE = "state.json"
    private const val QUEUE = "queue.json"
    /** Recent WhatsApp calls kept for the calls list after upload. */
    private const val HISTORY = "history.json"
    private const val HISTORY_MS = 7L * 24 * 60 * 60 * 1000
    private const val CUBE = "cube.json"
    /** Handled-file records are kept a little longer than files are looked at (7 days). */
    private const val CUBE_RECORD_MS = 8L * 24 * 60 * 60 * 1000
    private val lock = Any()

    /** A finished WhatsApp call waiting to upload. */
    data class QueuedCall(
        val clientKey: String,
        val pkg: String,
        val contact: String,
        val direction: String,
        val startedAt: Long,
        val durationSec: Long,
        val phone: String?,
        /** When the call connected; null for unanswered calls and calls queued by older versions. */
        val connectedAt: Long? = null,
        /** "notification" (listener) or "cube" (Cube-only call made from a recording). */
        val source: String = SOURCE_NOTIFICATION,
        /** A WhatsApp group call ([contact] is the group name). */
        val isGroup: Boolean = false,
    )

    const val SOURCE_NOTIFICATION = "notification"
    const val SOURCE_CUBE = "cube"

    fun trackerStore(context: Context): TrackerStore {
        val app = context.applicationContext
        return object : TrackerStore {
            override fun load(): TrackerState = synchronized(lock) { readState(app) }
            override fun save(state: TrackerState) = synchronized(lock) { write(app, STATE, encodeState(state).toString()) }
        }
    }

    fun enqueue(context: Context, calls: List<QueuedCall>) = synchronized(lock) {
        if (calls.isEmpty()) return@synchronized
        val current = readQueue(context)
        val known = current.map { it.clientKey }.toSet()
        writeQueue(context, current + calls.filter { it.clientKey !in known })

        // Same calls into the local history, so the calls list still shows them after upload.
        val cutoff = System.currentTimeMillis() - HISTORY_MS
        val history = readCalls(context, HISTORY).filter { it.startedAt >= cutoff }
        val inHistory = history.map { it.clientKey }.toSet()
        writeCalls(context, HISTORY, history + calls.filter { it.clientKey !in inHistory })
    }

    /**
     * A WhatsApp call for the on-screen list; [uploaded] = no longer waiting in the queue.
     * [recording]: [RECORDING_PENDING], [RECORDING_UPLOADED], or null (no recording attached).
     */
    data class HistoryEntry(val call: QueuedCall, val uploaded: Boolean, val recording: String? = null)

    /** WhatsApp calls from the last 7 days (display only), plus anything still queued. */
    fun recent(context: Context, now: Long = System.currentTimeMillis()): List<HistoryEntry> = synchronized(lock) {
        val queue = readQueue(context)
        val queued = queue.map { it.clientKey }.toSet()
        val history = readCalls(context, HISTORY).filter { it.startedAt >= now - HISTORY_MS }
        val inHistory = history.map { it.clientKey }.toSet()
        val recordings = readCube(context).files.values
            .filter { it.state == RECORDING_PENDING || it.state == RECORDING_UPLOADED }
            .associate { it.clientKey to it.state }
        (history + queue.filter { it.clientKey !in inHistory })
            .map { HistoryEntry(it, uploaded = it.clientKey !in queued, recording = recordings[it.clientKey]) }
    }

    fun queue(context: Context): List<QueuedCall> = synchronized(lock) { readQueue(context) }

    /** WhatsApp calls the tracker has in progress (not in the queue or history until they end). */
    fun activeCalls(context: Context): List<ActiveCall> = synchronized(lock) { readState(context).active }

    /**
     * Sets the number of calls still in the queue that have none (client_key → number),
     * and of the same calls in the history (display). Calls no longer queued (uploaded)
     * are left alone, so nothing already sent changes or is sent again.
     */
    fun setPhones(context: Context, phones: Map<String, String>) = synchronized(lock) {
        if (phones.isEmpty()) return@synchronized
        val queue = readQueue(context)
        val keys = queue.filter { it.phone == null && it.clientKey in phones }.map { it.clientKey }.toSet()
        if (keys.isEmpty()) return@synchronized
        fun fill(c: QueuedCall) = if (c.clientKey in keys && c.phone == null) c.copy(phone = phones.getValue(c.clientKey)) else c
        writeQueue(context, queue.map(::fill))
        writeCalls(context, HISTORY, readCalls(context, HISTORY).map(::fill))
    }

    fun removeFromQueue(context: Context, clientKeys: Set<String>) = synchronized(lock) {
        writeQueue(context, readQueue(context).filter { it.clientKey !in clientKeys })
    }

    /** Calls in progress are forgotten (tracking switched off). The queue stays. */
    fun clearTrackerState(context: Context) = synchronized(lock) { delete(context, STATE) }

    /** A different agent connected: nothing tracked for the previous agent may upload. */
    fun clearAll(context: Context) = synchronized(lock) {
        delete(context, STATE)
        delete(context, QUEUE)
        delete(context, HISTORY)  // the next agent mustn't see the previous agent's calls
        delete(context, CUBE)     // nor get the previous agent's recordings
        Log.i(TAG, "WhatsApp queue and state cleared (agent changed)")
    }

    // ---------- Cube ACR recordings ----------

    const val RECORDING_PENDING = "pending"
    const val RECORDING_UPLOADED = "uploaded"
    /** Server refused it (4xx), doesn't want it, file gone, or retried for 7 days. Never retried. */
    const val RECORDING_DROPPED = "dropped"
    /** One of several Cube files of a call, not the longest: never uploaded, never a Cube-only call. */
    const val RECORDING_FRAGMENT = "fragment"
    /** Cube recorded the ringing of a missed / unanswered call: never uploaded, never a Cube-only call. */
    const val RECORDING_UNANSWERED = "unanswered"
    /** Matched an answered call but has no audio (0 s / unreadable length): never uploaded. */
    const val RECORDING_EMPTY = "empty"
    /**
     * No answered notification call (Cube-only call, or a long file on a missed /
     * unanswered call): the server wouldn't keep it, so the audio is never sent.
     */
    const val RECORDING_WITHHELD = "withheld"

    /** One Cube file already handled (keyed by file name), and the call it belongs to. */
    data class CubeRecord(
        val clientKey: String,
        val path: String,
        val state: String,
        val firstSeen: Long,
    )

    /** A Cube-only call was made at [at]; [counted] = WhatsApp tracking was on with notification access. */
    data class FallbackMark(val at: Long, val counted: Boolean)

    data class CubeState(
        val files: Map<String, CubeRecord> = emptyMap(),
        /** client_key -> whether the server still wants its recording (from need_recording_keys). */
        val need: Map<String, Boolean> = emptyMap(),
        val fallbacks: List<FallbackMark> = emptyList(),
        /** Files not handled yet -> how their size changed across runs (stuck-Cube detection). */
        val growth: Map<String, CubeGrowth> = emptyMap(),
    )

    fun cubeState(context: Context): CubeState = synchronized(lock) { readCube(context) }

    /** Read-modify-write under the store lock; old records are pruned on the way. */
    fun updateCube(context: Context, now: Long = System.currentTimeMillis(), change: (CubeState) -> CubeState) =
        synchronized(lock) {
            val next = change(readCube(context))
            val keys = (readCalls(context, HISTORY) + readQueue(context)).map { it.clientKey }.toSet()
            val pruned = next.copy(
                files = next.files.filterValues { now - it.firstSeen <= CUBE_RECORD_MS },
                need = next.need.filterKeys { it in keys },
                fallbacks = next.fallbacks.filter { now - it.at <= CUBE_RECORD_MS },
                growth = next.growth.filterKeys { it !in next.files },
            )
            write(context, CUBE, encodeCube(pruned).toString())
        }

    /** Every WhatsApp call known locally (history + queue), for matching recordings. */
    fun allCalls(context: Context): List<QueuedCall> = synchronized(lock) {
        val history = readCalls(context, HISTORY)
        val inHistory = history.map { it.clientKey }.toSet()
        history + readQueue(context).filter { it.clientKey !in inHistory }
    }

    private fun readCube(context: Context): CubeState {
        val text = read(context, CUBE) ?: return CubeState()
        return try {
            val o = JSONObject(text)
            val files = o.optJSONObject("files")
            val need = o.optJSONObject("need")
            CubeState(
                files = files?.keys()?.asSequence()?.toList()?.associateWith { name ->
                    val f = files.getJSONObject(name)
                    CubeRecord(f.getString("client_key"), f.getString("path"), f.getString("state"), f.getLong("first_seen"))
                }.orEmpty(),
                need = need?.keys()?.asSequence()?.toList()?.associateWith { need.getBoolean(it) }.orEmpty(),
                fallbacks = o.optJSONArray("fallbacks").objects().map {
                    FallbackMark(it.getLong("at"), it.getBoolean("counted"))
                },
                growth = o.optJSONObject("growth")?.let { g ->
                    g.keys().asSequence().toList().associateWith { name ->
                        val e = g.getJSONObject(name)
                        CubeGrowth(e.getLong("size"), e.optLongOrNull("changed_at"), e.optBoolean("noted", false))
                    }
                }.orEmpty(),
            )
        } catch (e: Exception) {
            Log.w(TAG, "Corrupt $CUBE, starting empty: $e")
            CubeState()
        }
    }

    private fun encodeCube(s: CubeState) = JSONObject().apply {
        put("files", JSONObject().apply {
            s.files.forEach { (name, r) ->
                put(name, JSONObject().apply {
                    put("client_key", r.clientKey)
                    put("path", r.path)
                    put("state", r.state)
                    put("first_seen", r.firstSeen)
                })
            }
        })
        put("need", JSONObject().apply { s.need.forEach { (k, v) -> put(k, v) } })
        put("fallbacks", JSONArray().apply {
            s.fallbacks.forEach { f -> put(JSONObject().put("at", f.at).put("counted", f.counted)) }
        })
        put("growth", JSONObject().apply {
            s.growth.forEach { (name, g) ->
                put(name, JSONObject().apply {
                    put("size", g.size)
                    g.changedAt?.let { put("changed_at", it) }
                    if (g.noted) put("noted", true)
                })
            }
        })
    }

    // ---------- files ----------

    private fun file(context: Context, name: String) =
        File(File(context.applicationContext.filesDir, DIR).apply { mkdirs() }, name)

    private fun read(context: Context, name: String): String? = try {
        val f = AtomicFile(file(context, name))
        if (f.baseFile.exists()) String(f.readFully(), Charsets.UTF_8) else null
    } catch (e: Exception) {
        Log.w(TAG, "Couldn't read $name: $e")
        null
    }

    private fun write(context: Context, name: String, content: String) {
        val f = AtomicFile(file(context, name))
        val out = f.startWrite()
        try {
            out.write(content.toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (e: Exception) {
            f.failWrite(out)
            Log.w(TAG, "Couldn't write $name: $e")
        }
    }

    private fun delete(context: Context, name: String) {
        AtomicFile(file(context, name)).delete()
    }

    // ---------- JSON ----------

    private fun readState(context: Context): TrackerState {
        val text = read(context, STATE) ?: return TrackerState()
        return try {
            val o = JSONObject(text)
            TrackerState(
                active = o.optJSONArray("active").objects().map { a ->
                    ActiveCall(
                        pkg = a.getString("pkg"),
                        contact = a.getString("contact"),
                        direction = a.getString("direction"),
                        startedAt = a.getLong("started_at"),
                        connectedAt = a.optLongOrNull("connected_at"),
                        keys = a.optJSONArray("keys").strings().toSet(),
                        ringEndedAt = a.optLongOrNull("ring_ended_at"),
                        isGroup = a.optBoolean("is_group", false),
                    )
                },
                missed = o.optJSONArray("missed").objects().map { m ->
                    MissedMark(
                        pkg = m.getString("pkg"),
                        contact = m.getString("contact"),
                        at = m.getLong("at"),
                        notifWhen = m.optLongOrNull("notif_when"),
                    )
                },
            )
        } catch (e: Exception) {
            Log.w(TAG, "Corrupt state, starting empty: $e")
            TrackerState()
        }
    }

    private fun encodeState(s: TrackerState) = JSONObject().apply {
        put("active", JSONArray().apply {
            s.active.forEach { a ->
                put(JSONObject().apply {
                    put("pkg", a.pkg)
                    put("contact", a.contact)
                    put("direction", a.direction)
                    put("started_at", a.startedAt)
                    a.connectedAt?.let { put("connected_at", it) }
                    put("keys", JSONArray(a.keys.toList()))
                    a.ringEndedAt?.let { put("ring_ended_at", it) }
                    if (a.isGroup) put("is_group", true)
                })
            }
        })
        put("missed", JSONArray().apply {
            s.missed.forEach { m ->
                put(JSONObject().apply {
                    put("pkg", m.pkg)
                    put("contact", m.contact)
                    put("at", m.at)
                    m.notifWhen?.let { put("notif_when", it) }
                })
            }
        })
    }

    private fun readQueue(context: Context): List<QueuedCall> = readCalls(context, QUEUE)

    private fun writeQueue(context: Context, calls: List<QueuedCall>) = writeCalls(context, QUEUE, calls)

    private fun readCalls(context: Context, name: String): List<QueuedCall> {
        val text = read(context, name) ?: return emptyList()
        return try {
            JSONArray(text).objects().map { q ->
                QueuedCall(
                    clientKey = q.getString("client_key"),
                    pkg = q.getString("pkg"),
                    contact = q.getString("contact"),
                    direction = q.getString("direction"),
                    startedAt = q.getLong("started_at"),
                    durationSec = q.getLong("duration_sec"),
                    phone = if (q.isNull("phone")) null else q.optString("phone").takeIf { it.isNotBlank() },
                    connectedAt = q.optLongOrNull("connected_at"),
                    source = q.optString("source", SOURCE_NOTIFICATION).ifBlank { SOURCE_NOTIFICATION },
                    isGroup = q.optBoolean("is_group", false),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Corrupt $name, dropping it: $e")
            emptyList()
        }
    }

    private fun writeCalls(context: Context, name: String, calls: List<QueuedCall>) {
        val arr = JSONArray()
        calls.forEach { c ->
            arr.put(JSONObject().apply {
                put("client_key", c.clientKey)
                put("pkg", c.pkg)
                put("contact", c.contact)
                put("direction", c.direction)
                put("started_at", c.startedAt)
                put("duration_sec", c.durationSec)
                c.phone?.let { put("phone", it) }
                c.connectedAt?.let { put("connected_at", it) }
                put("source", c.source)
                put("is_group", c.isGroup)
            })
        }
        write(context, name, arr.toString())
    }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).map { getJSONObject(it) }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    private fun JSONObject.optLongOrNull(key: String): Long? =
        if (has(key) && !isNull(key)) getLong(key) else null
}
