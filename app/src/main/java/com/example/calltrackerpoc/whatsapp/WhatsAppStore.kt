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
 *  - queue.json: finished calls waiting to be sent to /calls/batch.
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
    )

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

    /** A WhatsApp call for the on-screen list; [uploaded] = no longer waiting in the queue. */
    data class HistoryEntry(val call: QueuedCall, val uploaded: Boolean)

    /** WhatsApp calls from the last 7 days (display only), plus anything still queued. */
    fun recent(context: Context, now: Long = System.currentTimeMillis()): List<HistoryEntry> = synchronized(lock) {
        val queue = readQueue(context)
        val queued = queue.map { it.clientKey }.toSet()
        val history = readCalls(context, HISTORY).filter { it.startedAt >= now - HISTORY_MS }
        val inHistory = history.map { it.clientKey }.toSet()
        (history + queue.filter { it.clientKey !in inHistory })
            .map { HistoryEntry(it, uploaded = it.clientKey !in queued) }
    }

    fun queue(context: Context): List<QueuedCall> = synchronized(lock) { readQueue(context) }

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
        Log.i(TAG, "WhatsApp queue and state cleared (agent changed)")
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
