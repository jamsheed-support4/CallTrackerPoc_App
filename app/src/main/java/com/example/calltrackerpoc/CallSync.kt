package com.example.calltrackerpoc

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Which calls get synced and how the last_synced_id watermark moves.
 * Shared by the background SyncWorker and the manual Sync button.
 */
object CallSync {

    private const val TAG = "CallSync"

    sealed interface Baseline {
        /** A real watermark already exists — safe to sync. */
        data object Exists : Baseline
        /** Baseline was set just now. Sync nothing this run (first run). */
        data class JustSet(val id: Long) : Baseline
        /** Call log can't be read yet. No baseline saved; don't sync. */
        data object NotReadable : Baseline
    }

    /**
     * First run only ("start from now"): if no real watermark exists, set it to
     * the current highest call-log _ID so existing calls are never synced.
     * Only does so when the call log is actually readable (permission granted
     * AND maxId > 0); otherwise saves nothing, so a 0 baseline can't happen.
     * Never runs again once a watermark exists (it survives logout/re-login).
     */
    suspend fun ensureBaseline(context: Context): Baseline = withContext(Dispatchers.IO) {
        if (ApiClient.hasLastSyncedId(context)) return@withContext Baseline.Exists

        val permission = hasCallLogPermission(context)
        val maxId = if (!permission) 0L else try {
            CallLogReader.maxId(context)
        } catch (e: SecurityException) {
            0L
        }
        val readable = permission && maxId > 0L

        if (!readable) {
            Log.i(TAG, "First-run baseline NOT set: call log not readable " +
                "(permission=$permission, maxId=$maxId). Waiting; nothing synced.")
            return@withContext Baseline.NotReadable
        }

        val saved = ApiClient.commitLastSyncedId(context, maxId)
        Log.i(TAG, "First-run baseline set: last_synced_id=$maxId " +
            "(callLogReadable=true, permission=$permission, savedToDisk=$saved). " +
            "Calls with _ID <= $maxId will not be synced.")
        Baseline.JustSet(maxId)
    }

    /**
     * Syncs every call with _ID > watermark, oldest first, one page at a time.
     * After each page is accepted by the server, [onPageSynced] runs (recording
     * uploads) and then the watermark moves to that page's last _ID. Stops when
     * caught up, or at the first failure — the watermark then stays at the last
     * fully synced page, so the next run resumes there and nothing is skipped.
     *
     * Returns the number of calls synced, or the first error (including
     * SecurityException if call-log permission is missing).
     */
    suspend fun syncPending(
        context: Context,
        deviceId: String,
        userId: String,
        onPageSynced: suspend (page: List<CallEntry>, needIds: List<String>) -> Unit,
    ): Result<Int> {
        // Safety net: never sync without a real watermark, or we'd read from
        // _ID 0 and upload the entire history. Callers run ensureBaseline first.
        if (!ApiClient.hasLastSyncedId(context)) {
            Log.w(TAG, "syncPending skipped: no baseline yet")
            return Result.success(0)
        }

        var total = 0
        try {
            var lastId = ApiClient.getLastSyncedId(context)
            while (true) {
                val page = withContext(Dispatchers.IO) {
                    CallLogReader.readPageAfterId(context, lastId, CallLogReader.DEFAULT_LIMIT)
                }
                if (page.isEmpty()) break

                val needIds = ApiClient.syncCalls(context, deviceId, userId, page)
                    .getOrElse { return Result.failure(it) }

                onPageSynced(page, needIds)

                // Page is ascending by _ID, so the last entry is the highest.
                // Never move the watermark backwards (e.g. worker and button racing).
                val pageMax = page.last().id
                if (pageMax > ApiClient.getLastSyncedId(context)) {
                    ApiClient.saveLastSyncedId(context, pageMax)
                }
                lastId = pageMax
                total += page.size

                if (page.size < CallLogReader.DEFAULT_LIMIT) break  // caught up
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return Result.success(total)
    }
}
