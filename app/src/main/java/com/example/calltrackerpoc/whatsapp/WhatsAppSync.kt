package com.example.calltrackerpoc.whatsapp

import android.content.Context
import android.util.Log
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.calltrackerpoc.ApiClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Sends the WhatsApp call queue to /calls/batch. Separate from the CallLog
 * watermark: a call leaves the queue only after the server accepted it, and
 * re-sending the same client_key is safe (the server dedupes).
 */
object WhatsAppSync {

    private const val TAG = "WhatsAppSync"
    private const val PAGE = 100
    private val mutex = Mutex()

    /**
     * Number of calls sent, or the first error (UnauthorizedException on 401/403).
     * Also handles Cube recordings: new files are matched (or become Cube-only
     * calls) before the queue is sent, and matched files upload after it, once
     * their call is on the server. A recording problem never fails the call sync,
     * except a 401/403.
     */
    suspend fun syncPending(context: Context, deviceId: String, userId: String): Result<Int> = mutex.withLock {
        try {
            withContext(Dispatchers.IO) { WhatsAppTracking.flushExpired(context) }
            val waiting = withContext(Dispatchers.IO) { matchRecordings(context) }
            // Contacts access may have been allowed since these calls were queued.
            withContext(Dispatchers.IO) { backfillPhones(context) }
            val pending = withContext(Dispatchers.IO) { WhatsAppStore.queue(context) }
            var sent = 0
            for (page in pending.chunked(PAGE)) {
                val needKeys = ApiClient.syncWhatsAppCalls(context, deviceId, userId, page)
                    .getOrElse { return@withLock Result.failure(it) }
                withContext(Dispatchers.IO) {
                    WhatsAppRecordings.recordNeed(context, page.map { it.clientKey }, needKeys)
                    WhatsAppStore.removeFromQueue(context, page.map { it.clientKey }.toSet())
                }
                sent += page.size
            }
            if (sent > 0) Log.i(TAG, "Sent $sent WhatsApp call(s)")

            WhatsAppRecordings.uploadPending(context, deviceId).onFailure { e ->
                if (e is ApiClient.UnauthorizedException) return@withLock Result.failure(e)
            }
            // A Cube file is waiting for its notification call (or for the 5-minute fallback).
            if (waiting) WhatsAppSyncWorker.enqueue(context, delaySeconds = 60)
            Result.success(sent)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun backfillPhones(context: Context) {
        try {
            WhatsAppTracking.backfillPhones(context)
        } catch (e: Exception) {
            Log.w(TAG, "Phone number lookup failed: $e")
        }
    }

    private fun matchRecordings(context: Context): Boolean =
        try {
            WhatsAppRecordings.process(context)
        } catch (e: Exception) {
            Log.w(TAG, "Cube recording matching failed: $e")
            false
        }
}

/** Sends queued WhatsApp calls soon after a call ends, instead of waiting for the 15-minute sync. */
class WhatsAppSyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val ctx = applicationContext
        val userId = ApiClient.getUserId(ctx) ?: return Result.success()
        val deviceId = ApiClient.getDeviceId(ctx) ?: return Result.success()  // the periodic sync registers
        if (ApiClient.getToken(ctx) == null) return Result.success()
        return WhatsAppSync.syncPending(ctx, deviceId, userId).fold(
            onSuccess = { Result.success() },
            onFailure = { e ->
                // 401/403: ApiClient already disconnected the phone. Nothing to retry.
                if (e is ApiClient.UnauthorizedException) Result.failure()
                else {
                    Log.w("WhatsAppSyncWorker", "Will retry: $e")
                    Result.retry()
                }
            },
        )
    }

    companion object {
        private const val WORK_NAME = "whatsapp_sync"

        fun enqueue(context: Context, delaySeconds: Long = 0) {
            val request = OneTimeWorkRequestBuilder<WhatsAppSyncWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInitialDelay(delaySeconds, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
        }
    }
}
