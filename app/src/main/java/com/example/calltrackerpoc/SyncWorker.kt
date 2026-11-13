package com.example.calltrackerpoc

import android.content.Context
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.calltrackerpoc.whatsapp.WhatsAppSync
import com.example.calltrackerpoc.whatsapp.WhatsAppTracking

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
        // A 401/403 here means the admin disconnected this phone: stop right away.
        ApiClient.heartbeat(ctx).onFailure { e ->
            if (e is ApiClient.UnauthorizedException) return onError(ctx, "heartbeat", e)
            Log.w("SyncWorker", "Heartbeat failed: ${e.message}")
        }

        // WhatsApp calls have their own queue, independent of the call-log watermark,
        // so they go out before the baseline step (which can end this run early).
        // A transient failure is only logged: the queue is kept and retried next run.
        WhatsAppTracking.ensureListenerBound(ctx)
        ApiClient.getDeviceId(ctx)?.let { devId ->
            WhatsAppSync.syncPending(ctx, devId, userId).onFailure { e ->
                if (e is ApiClient.UnauthorizedException) return onError(ctx, "whatsapp", e)
                Log.w(TAG, "WhatsApp sync failed: ${e.message}")
            }
        }

        return try {
            // No marker yet: resume from the server's time, or start from now.
            // Until the call log is readable there's no marker, so don't sync;
            // the next periodic run tries again.
            when (CallSync.ensureBaseline(ctx)) {
                CallSync.Baseline.NotReadable -> return Result.success()
                is CallSync.Baseline.JustSet -> return Result.success()  // start from now: sync nothing
                is CallSync.Baseline.Resumed -> Unit  // backlog since resume_from: sync it now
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
     * Permanent errors (permission revoked, 401/403, token gone) won't fix themselves
     * by retrying, so stop this run without Result.retry().
     * - Permission revoked: the periodic schedule still fires next cycle, so it
     *   recovers on its own once the user re-grants permission.
     * - 401/403 / token gone: the admin disconnected this phone. ApiClient already
     *   cleared the token, stored the flag the UI reads, and cancelled the periodic
     *   work; stop() here again makes sure nothing keeps retrying. The next connect
     *   schedules sync again.
     * Everything else (no network, timeout, 5xx, Render cold start) is retried.
     */
    private fun onError(ctx: Context, step: String, e: Throwable?): Result {
        val disconnected = e is ApiClient.UnauthorizedException || ApiClient.getToken(ctx) == null
        if (disconnected) {
            Log.e(TAG, "Disconnected by admin at $step, stopping background sync: $e")
            SyncScheduler.stop(ctx)
            return Result.failure()
        }
        val permanent = e is SecurityException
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
