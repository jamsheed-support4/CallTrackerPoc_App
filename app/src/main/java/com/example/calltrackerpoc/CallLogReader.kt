package com.example.calltrackerpoc

import android.content.Context
import android.provider.CallLog

/** One row from the phone's call history. */
data class CallEntry(
    val id: Long,            // CallLog._ID — unique per phone, later used to avoid duplicate uploads
    val number: String,
    val name: String?,       // contact name if saved in contacts
    val type: String,        // Incoming / Outgoing / Missed / Rejected ...
    val startedAt: Long,     // epoch millis
    val durationSec: Long,
    val simId: String?,      // which SIM handled the call (for filtering the company SIM later)
)

object CallLogReader {
    const val DEFAULT_LIMIT = 20   // one limit used everywhere (safety cap) // TESTING — set back to 200 for real use

    /**
     * Reads calls newer than [afterId] (by CallLog._ID), newest first, capped at [limit].
     * Pass afterId = 0 to read the most recent calls regardless (first sync / safety).
     */
    fun read(context: Context, limit: Int = DEFAULT_LIMIT, afterId: Long = 0L): List<CallEntry> {
        val projection = arrayOf(
            CallLog.Calls._ID,
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
            CallLog.Calls.PHONE_ACCOUNT_ID,
        )

        // Only fetch calls with _ID greater than the last one we synced.
        val selection = if (afterId > 0) "${CallLog.Calls._ID} > ?" else null
        val selectionArgs = if (afterId > 0) arrayOf(afterId.toString()) else null

        val result = mutableListOf<CallEntry>()

        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            selection,
            selectionArgs,
            "${CallLog.Calls.DATE} DESC",
        )?.use { c ->
            val idCol = c.getColumnIndexOrThrow(CallLog.Calls._ID)
            val numberCol = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val nameCol = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
            val typeCol = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
            val dateCol = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val durationCol = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)
            val simCol = c.getColumnIndexOrThrow(CallLog.Calls.PHONE_ACCOUNT_ID)

            while (c.moveToNext() && result.size < limit) {
                result += CallEntry(
                    id = c.getLong(idCol),
                    number = c.getString(numberCol).orEmpty(),
                    name = c.getString(nameCol)?.takeIf { it.isNotBlank() },
                    type = typeLabel(c.getInt(typeCol)),
                    startedAt = c.getLong(dateCol),
                    durationSec = c.getLong(durationCol),
                    simId = c.getString(simCol),
                )
            }
        }
        return result
    }

    private fun typeLabel(type: Int): String = when (type) {
        CallLog.Calls.INCOMING_TYPE -> "Incoming"
        CallLog.Calls.OUTGOING_TYPE -> "Outgoing"
        CallLog.Calls.MISSED_TYPE -> "Missed"
        CallLog.Calls.REJECTED_TYPE -> "Rejected"
        CallLog.Calls.BLOCKED_TYPE -> "Blocked"
        CallLog.Calls.VOICEMAIL_TYPE -> "Voicemail"
        else -> "Other"
    }
}