package com.example.calltrackerpoc

import android.content.Context
import android.database.Cursor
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
    // Sync page size, and how many calls the on-screen list shows. Sync reads in
    // pages of this size until caught up, so it never drops calls.
    const val DEFAULT_LIMIT = 200

    private val projection = arrayOf(
        CallLog.Calls._ID,
        CallLog.Calls.NUMBER,
        CallLog.Calls.CACHED_NAME,
        CallLog.Calls.TYPE,
        CallLog.Calls.DATE,
        CallLog.Calls.DURATION,
        CallLog.Calls.PHONE_ACCOUNT_ID,
    )

    /**
     * For SYNC: the next page of calls with _ID > [afterId], oldest _ID first,
     * at most [limit]. Read and marked by the same column (_ID), so the last
     * entry's id is a safe watermark: everything up to it has been read.
     */
    fun readPageAfterId(context: Context, afterId: Long, limit: Int = DEFAULT_LIMIT): List<CallEntry> {
        val result = mutableListOf<CallEntry>()
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            projection,
            "${CallLog.Calls._ID} > ?",
            arrayOf(afterId.toString()),
            "${CallLog.Calls._ID} ASC",
        )?.use { c -> readRows(c, limit, result) }
        return result
    }

    /**
     * Highest _ID currently in the call log, or 0 if no row could be read.
     * Throws SecurityException without permission on stock Android; some OEM
     * builds instead return an empty/null cursor, which also yields 0 — so
     * callers must treat 0 as "not readable", never as a real ID.
     */
    fun maxId(context: Context): Long {
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls._ID),
            null,
            null,
            "${CallLog.Calls._ID} DESC",
        )?.use { c ->
            if (c.moveToFirst()) return c.getLong(c.getColumnIndexOrThrow(CallLog.Calls._ID))
        }
        return 0L
    }

    /**
     * Highest _ID among calls with date <= [millis], or null if there is none.
     * Used to turn a server resume time into a sync marker. Throws
     * SecurityException without permission.
     */
    fun maxIdAtOrBefore(context: Context, millis: Long): Long? {
        context.contentResolver.query(
            CallLog.Calls.CONTENT_URI,
            arrayOf(CallLog.Calls._ID),
            "${CallLog.Calls.DATE} <= ?",
            arrayOf(millis.toString()),
            "${CallLog.Calls._ID} DESC",
        )?.use { c ->
            if (c.moveToFirst()) return c.getLong(c.getColumnIndexOrThrow(CallLog.Calls._ID))
        }
        return null
    }

    /**
     * For DISPLAY only (the on-screen list): calls newer than [afterId], newest
     * first by date, capped at [limit]. Not used by sync.
     */
    fun read(context: Context, limit: Int = DEFAULT_LIMIT, afterId: Long = 0L): List<CallEntry> {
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
        )?.use { c -> readRows(c, limit, result) }
        return result
    }

    private fun readRows(c: Cursor, limit: Int, result: MutableList<CallEntry>) {
        val idCol = c.getColumnIndexOrThrow(CallLog.Calls._ID)
        val numberCol = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
        val nameCol = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
        val typeCol = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
        val dateCol = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
        val durationCol = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)
        val simCol = c.getColumnIndexOrThrow(CallLog.Calls.PHONE_ACCOUNT_ID)

        while (result.size < limit && c.moveToNext()) {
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