package com.example.calltrackerpoc

import android.content.Context
import android.os.Environment
import android.util.Log
import com.example.calltrackerpoc.whatsapp.WhatsAppTracking
import org.json.JSONObject
import java.io.File

/**
 * The `recording_sources` object sent with every heartbeat and connect. The
 * server replaces its stored copy on each report, so the full object is sent.
 */
object RecordingSources {

    private const val CUBE_FOLDER = "Documents/CubeCallRecorder"
    private const val CUBE_WINDOW_MS = 7L * 24 * 60 * 60 * 1000

    /** Touches the disk (Cube folder scan): call off the main thread. */
    fun json(context: Context): JSONObject = JSONObject().apply {
        put("phone_calls", phoneCalls(context))
        put("whatsapp_tracking", WhatsAppTracking.isEnabled(context))
        put("whatsapp_recording", false)
        put("notification_access", WhatsAppTracking.hasNotificationAccess(context))
    }

    /** "cube" when Cube ACR saved a phone-call recording (phone_…) in the last 7 days, else "dialer". */
    fun phoneCalls(context: Context, now: Long = System.currentTimeMillis()): String =
        try {
            if (cubeActive(context, now)) "cube" else "dialer"
        } catch (e: Exception) {
            Log.w("RecordingSources", "Cube check failed: $e")
            "dialer"
        }

    private fun cubeActive(context: Context, now: Long): Boolean {
        if (!hasAllFilesAccess(context)) return false
        val custom = ApiClient.getCustomRecordingFolder(context)
            ?.takeIf { it.contains("CubeCallRecorder", ignoreCase = true) }
            ?.let(::File)
        val folders = listOfNotNull(File(Environment.getExternalStorageDirectory(), CUBE_FOLDER), custom)
            .filter { it.isDirectory }
        val cutoff = now - CUBE_WINDOW_MS
        return folders.any { folder ->
            folder.walkTopDown().maxDepth(3).any {
                it.isFile && it.name.startsWith("phone_", ignoreCase = true) && it.lastModified() >= cutoff
            }
        }
    }
}
