package com.example.calltrackerpoc

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Which calls get synced and how the last_synced_id watermark moves.
 * Shared by the background SyncWorker and the manual Sync button.
 */
object CallSync {

    /**
     * First run only ("start from now"): if the watermark has never been set,
     * set it to the current highest call-log _ID so existing calls are skipped.
     * Never runs again once a watermark exists (it survives logout/re-login).
     * Returns true if the baseline was set by this call.
     */
    suspend fun ensureBaseline(context: Context): Boolean = withContext(Dispatchers.IO) {
        if (ApiClient.hasLastSyncedId(context)) return@withContext false
        ApiClient.saveLastSyncedId(context, CallLogReader.maxId(context))
        true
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
