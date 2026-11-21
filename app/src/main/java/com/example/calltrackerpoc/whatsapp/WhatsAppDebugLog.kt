package com.example.calltrackerpoc.whatsapp

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The last [MAX] raw WhatsApp CALL notifications, for tuning the rules on real
 * phones. Only notifications that passed [WhatsAppCallRules.isCallCandidate]
 * are logged, so message notifications (and their content) never get here.
 * Also holds a few matcher notes ([note]).
 */
object WhatsAppDebugLog {

    const val MAX = 200
    private const val NOTE = "note"
    private const val FILE = "debug_log.json"
    private val lock = Any()

    data class Entry(
        val time: Long,
        val event: String,  // "posted" / "removed"
        val pkg: String,
        val kind: String?,
        val category: String?,
        val channelId: String?,
        val key: String,
        val title: String?,
        val text: String?,
        val actions: List<String>,
        val chronometer: Boolean,
        val ongoingFlag: Boolean,
        val groupSummary: Boolean,
        val whenMillis: Long,
        /** [WhatsAppCallRules.isGroupCall] for this notification. */
        val isGroup: Boolean = false,
    )

    fun add(context: Context, event: String, n: WaNotification, kind: WaCallKind?, now: Long) {
        val e = Entry(now, event, n.packageName, kind?.name, n.category, n.channelId, n.key, n.title, n.text,
            n.actions, n.chronometer, n.ongoingFlag, n.isGroupSummary, n.whenMillis, WhatsAppCallRules.isGroupCall(n))
        synchronized(lock) {
            write(context, (read(context) + e).takeLast(MAX))
        }
    }

    /** A matcher event worth seeing next to the notifications (e.g. a long Cube file kept on a missed call). */
    fun note(context: Context, text: String, now: Long) {
        val e = Entry(now, NOTE, "", null, null, null, "", null, text, emptyList(), false, false, false, 0)
        synchronized(lock) {
            write(context, (read(context) + e).takeLast(MAX))
        }
    }

    /** Oldest first. */
    fun entries(context: Context): List<Entry> = synchronized(lock) { read(context) }

    fun clear(context: Context) = synchronized(lock) { atomic(context).delete() }

    fun format(e: Entry): String {
        val t = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US).format(Date(e.time))
        if (e.event == NOTE) return "$t NOTE ${e.text.orEmpty()}"
        val w = if (e.whenMillis > 0) SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(e.whenMillis)) else "-"
        return "$t ${e.event.uppercase()} ${e.pkg} kind=${e.kind ?: "-"} cat=${e.category ?: "-"} " +
            "channel=${e.channelId ?: "-"} title=\"${e.title.orEmpty()}\" text=\"${e.text.orEmpty()}\" " +
            "actions=${e.actions} chrono=${e.chronometer} ongoing=${e.ongoingFlag} " +
            "summary=${e.groupSummary} group=${e.isGroup} when=$w key=${e.key}"
    }

    fun export(context: Context): String =
        entries(context).joinToString("\n", prefix = "Dialync WhatsApp call notification log\n", transform = ::format)

    // ---------- file ----------

    private fun atomic(context: Context) =
        AtomicFile(File(File(context.applicationContext.filesDir, "whatsapp").apply { mkdirs() }, FILE))

    private fun read(context: Context): List<Entry> = try {
        val f = atomic(context)
        if (!f.baseFile.exists()) emptyList() else {
            val arr = JSONArray(String(f.readFully(), Charsets.UTF_8))
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                val actions = o.optJSONArray("actions")
                Entry(
                    time = o.getLong("time"),
                    event = o.getString("event"),
                    pkg = o.getString("pkg"),
                    kind = o.optStr("kind"),
                    category = o.optStr("category"),
                    channelId = o.optStr("channel"),
                    key = o.optString("key"),
                    title = o.optStr("title"),
                    text = o.optStr("text"),
                    actions = if (actions == null) emptyList() else (0 until actions.length()).map { actions.getString(it) },
                    chronometer = o.optBoolean("chrono"),
                    ongoingFlag = o.optBoolean("ongoing"),
                    groupSummary = o.optBoolean("summary"),
                    whenMillis = o.optLong("when"),
                    isGroup = o.optBoolean("is_group"),
                )
            }
        }
    } catch (e: Exception) {
        emptyList()
    }

    private fun write(context: Context, entries: List<Entry>) {
        val arr = JSONArray()
        entries.forEach { e ->
            arr.put(JSONObject().apply {
                put("time", e.time)
                put("event", e.event)
                put("pkg", e.pkg)
                put("kind", e.kind)
                put("category", e.category)
                put("channel", e.channelId)
                put("key", e.key)
                put("title", e.title)
                put("text", e.text)
                put("actions", JSONArray(e.actions))
                put("chrono", e.chronometer)
                put("ongoing", e.ongoingFlag)
                put("summary", e.groupSummary)
                put("when", e.whenMillis)
                put("is_group", e.isGroup)
            })
        }
        val f = atomic(context)
        val out = f.startWrite()
        try {
            out.write(arr.toString().toByteArray(Charsets.UTF_8))
            f.finishWrite(out)
        } catch (ex: Exception) {
            f.failWrite(out)
        }
    }

    private fun JSONObject.optStr(key: String): String? = if (isNull(key)) null else optString(key)
}
