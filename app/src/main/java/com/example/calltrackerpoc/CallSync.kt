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
        /** Baseline was set just now ("start from now"). Sync nothing this run. */
        data class JustSet(val id: Long) : Baseline
        /**
         * Marker was set from the server's resume_from just now: every call after
         * that time is pending. Safe to sync right away (in pages).
         */
        data class Resumed(val fromMillis: Long, val id: Long) : Baseline
        /** Call log can't be read yet. No baseline saved; don't sync. */
        data object NotReadable : Baseline
    }

    /**
     * Runs only while no marker exists (first run, or after connecting with no
     * marker for this agent). Two ways to set it:
     *  - a resume time from connect is pending: marker = highest _ID whose date
     *    <= resume time (0 if none), so every later call uploads;
     *  - otherwise "start from now": marker = current highest _ID, so existing
     *    calls are never synced.
     * Only does so when the call log is actually readable (permission granted
     * AND maxId > 0); otherwise saves nothing (and keeps the pending resume).
     * Never runs again once a marker exists (it survives disconnect/re-connect).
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

        val resumeFrom = ApiClient.getResumeFrom(context)
        if (resumeFrom != null) {
            val marker = try {
                CallLogReader.maxIdAtOrBefore(context, resumeFrom) ?: 0L
            } catch (e: SecurityException) {
                return@withContext Baseline.NotReadable
            }
            // Keep resume_from: syncPending filters the backlog by date until caught up.
            val saved = ApiClient.commitLastSyncedId(context, marker, keepResumeFrom = true)
            Log.i(TAG, "resume from ${java.time.Instant.ofEpochMilli(resumeFrom)}, marker $marker " +
                "(savedToDisk=$saved). Calls with _ID > $marker and date > resume_from will be synced.")
            return@withContext Baseline.Resumed(resumeFrom, marker)
        }

        val saved = ApiClient.commitLastSyncedId(context, maxId)
        Log.i(TAG, "baseline now: last_synced_id=$maxId " +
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

        // Set while a resume backlog is in progress: calls dated <= it are skipped,
        // even with an _ID above the marker (restored call log on a new phone).
        val resumeFrom = ApiClient.getResumeFrom(context)

        var total = 0
        var skipped = 0
        try {
            var lastId = ApiClient.getLastSyncedId(context)
            while (true) {
                val page = withContext(Dispatchers.IO) {
                    CallLogReader.readPageAfterId(context, lastId, CallLogReader.DEFAULT_LIMIT)
                }
                if (page.isEmpty()) break

                val toSend = if (resumeFrom == null) page else page.filter { it.startedAt > resumeFrom }
                skipped += page.size - toSend.size

                // A page of only skipped calls sends nothing, but the marker still moves past it.
                if (toSend.isNotEmpty()) {
                    val needIds = ApiClient.syncCalls(context, deviceId, userId, toSend)
                        .getOrElse { return Result.failure(it) }
                    onPageSynced(toSend, needIds)
                }

                // Page is ascending by _ID, so the last entry is the highest.
                // Never move the watermark backwards (e.g. worker and button racing).
                val pageMax = page.last().id
                if (pageMax > ApiClient.getLastSyncedId(context)) {
                    ApiClient.saveLastSyncedId(context, pageMax)
                }
                lastId = pageMax
                total += toSend.size

                if (page.size < CallLogReader.DEFAULT_LIMIT) break  // caught up
            }
            // Caught up with no failure: the resume backlog is done, stop filtering.
            if (resumeFrom != null) {
                ApiClient.clearResumeFrom(context)
                Log.i(TAG, "Resume backlog fully synced (skipped $skipped calls dated <= " +
                    "${java.time.Instant.ofEpochMilli(resumeFrom)}); resume_from cleared")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.failure(e)
        }
        return Result.success(total)
    }

    data class RetryStats(val pending: Int, val matched: Int, val uploaded: Int)

    /**
     * Safety net for recordings the per-page step missed (file not saved yet, or
     * upload failed). Asks the server which recent calls still lack audio, scans
     * the recording folders once, and uploads any match.
     *
     * Runs every cycle, separate from the call marker: it never reads or moves
     * last_synced_id and never throws (except cancellation), so a missing or
     * failed recording can't block call syncing. The server stops listing a
     * call once its recording uploads, which ends the retries for that call.
     */
    suspend fun retryPendingRecordings(context: Context, deviceId: String): RetryStats {
        try {
            // Without file access no recording can be found, so don't ask the server.
            if (!hasAllFilesAccess(context)) return RetryStats(0, 0, 0)

            val pending = ApiClient.pendingRecordings(context).getOrElse {
                Log.w(TAG, "Recording retry: couldn't fetch pending list: ${it.message}")
                return RetryStats(0, 0, 0)
            }
            if (pending.isEmpty()) return RetryStats(0, 0, 0)

            // One fresh folder scan per cycle, shared by all pending calls.
            val matches = withContext(Dispatchers.IO) {
                val files = RecordingFinder.listRecordings(context)
                pending.mapNotNull { p -> RecordingFinder.match(p.call, files)?.let { p to it } }
            }

            var uploaded = 0
            for ((p, file) in matches) {
                ApiClient.uploadRecording(context, deviceId, p.clientCallId, file).fold(
                    onSuccess = { uploaded++ },
                    onFailure = { Log.w(TAG, "Recording retry: upload failed for ${p.clientCallId}: ${it.message}") },
                )
            }
            Log.i(TAG, "Recording retry: pending=${pending.size}, matched=${matches.size}, uploaded=$uploaded")
            return RetryStats(pending.size, matches.size, uploaded)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Recording retry failed: $e")
            return RetryStats(0, 0, 0)
        }
    }
}
