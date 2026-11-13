package com.example.calltrackerpoc

import android.content.Context
import android.util.Log
import com.example.calltrackerpoc.whatsapp.WhatsAppRecordings
import com.example.calltrackerpoc.whatsapp.WhatsAppTracking
import org.json.JSONObject
import java.io.File

/**
 * The `recording_sources` object sent with every heartbeat and connect. The
 * server replaces its stored copy on each report, so the full object is sent.
 */
object RecordingSources {

    /** Touches the disk (recording folder scan): call off the main thread. */
    fun json(context: Context): JSONObject = JSONObject().apply {
        put("phone_calls", phoneCalls(context))
        put("whatsapp_tracking", WhatsAppTracking.isEnabled(context))
        put("whatsapp_recording", safe { WhatsAppRecordings.isReportedOn(context) })
        put("notification_access", WhatsAppTracking.hasNotificationAccess(context))
        put("whatsapp_notifications_suspect", safe { WhatsAppRecordings.notificationsSuspect(context) })
    }

    /**
     * "cube" when the folder Dialync reads recordings from is Cube ACR's, else "dialer".
     * That folder is the one picked on the Setup screen (when it still exists),
     * otherwise the automatically detected one — the same one Setup displays.
     */
    fun phoneCalls(context: Context): String =
        try {
            if (RecordingFinder.isCubeFolder(recordingFolder(context))) "cube" else "dialer"
        } catch (e: Exception) {
            Log.w("RecordingSources", "Recording folder check failed: $e")
            "dialer"
        }

    private fun recordingFolder(context: Context): File? {
        if (!hasAllFilesAccess(context)) return null  // nothing is read without file access
        return RecordingFinder.customFolder(context) ?: RecordingFinder.activeFolder(context)
    }

    private inline fun safe(block: () -> Boolean): Boolean =
        try {
            block()
        } catch (e: Exception) {
            Log.w("RecordingSources", "Check failed: $e")
            false
        }
}
