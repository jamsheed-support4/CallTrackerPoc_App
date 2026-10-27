package com.example.calltrackerpoc

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters

class SyncWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext

        // Must be logged in, else nothing to do.
        val token = ApiClient.getToken(ctx) ?: return Result.success()
        val userId = ApiClient.getUserId(ctx) ?: return Result.success()

        // Report in every cycle, even with no new calls. Best-effort only:
        // a failure is logged and never affects the sync or the watermark.
        ApiClient.heartbeat(ctx).onFailure { e ->
            Log.w("SyncWorker", "Heartbeat failed: ${e.message}")
        }

        return try {
            // First run ever: start from now, don't upload the existing call history.
            // Until the call log is readable there's no baseline, so don't sync;
            // the next periodic run tries again.
            when (CallSync.ensureBaseline(ctx)) {
                CallSync.Baseline.NotReadable -> return Result.success()
                is CallSync.Baseline.JustSet -> return Result.success()  // first run: sync nothing
                CallSync.Baseline.Exists -> Unit
            }

            // Ensure device is registered.
            var deviceId = ApiClient.getDeviceId(ctx)
            if (deviceId == null) {
                val reg = ApiClient.registerDevice(
                    ctx,
                    brand = android.os.Build.MANUFACTURER,
                    model = android.os.Build.MODEL,
                    androidVersion = android.os.Build.VERSION.RELEASE,
                )
                deviceId = reg.getOrNull() ?: return onError(ctx, "register", reg.exceptionOrNull())
            }

            // Syncs every new call page by page (oldest _ID first); the watermark
            // advances after each successful page, so a backlog is never skipped.
            val devId: String = deviceId
            val syncResult = CallSync.syncPending(ctx, devId, userId) { calls, needIds ->
                if (hasAllFilesAccess(ctx)) {
                    val files = RecordingFinder.listRecordings(ctx)
                    for (call in calls) {
                        if (call.id.toString() !in needIds) continue
                        val recFile = RecordingFinder.match(call, files) ?: continue
                        ApiClient.uploadRecording(ctx, devId, call.id.toString(), recFile)
                    }
                }
            }

            // Retry recordings the server still lacks (also on cycles with no new
            // calls). Never throws and never touches the watermark or the result.
            CallSync.retryPendingRecordings(ctx, devId)

            syncResult.exceptionOrNull()?.let { return onError(ctx, "sync", it) }
            Result.success()
        } catch (e: Exception) {
            onError(ctx, "worker", e)
        }
    }

    /**
     * Permanent errors (permission revoked, 401, token gone) won't fix themselves
     * by retrying, so stop this run. The periodic schedule still fires next cycle,
     * so it recovers on its own once the user re-grants permission or logs in again.
     * A 401 already clears the session and flips the UI to Connect (ApiClient.sessionExpired).
     * Everything else (no network, timeout, 5xx, Render cold start) is retried.
     */
    private fun onError(ctx: Context, step: String, e: Throwable?): Result {
        val permanent = e is SecurityException ||
            e is ApiClient.UnauthorizedException ||
            ApiClient.getToken(ctx) == null
        return if (permanent) {
            Log.e(TAG, "Permanent failure at $step, not retrying: $e")
            Result.failure()
        } else {
            Log.w(TAG, "Transient failure at $step, will retry: $e")
            Result.retry()
        }
    }

    private companion object {
        const val TAG = "SyncWorker"
    }
}
