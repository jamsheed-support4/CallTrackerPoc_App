package com.example.calltrackerpoc

import android.content.Context
import android.os.Environment
import java.io.File
import kotlin.math.abs

/**
 * Finds the audio file that the phone's own dialer saved for a call.
 * Our app does NOT record — it only locates the file the dialer created.
 */
object RecordingFinder {

    // Common places where phone dialers save call recordings.
    // These vary by brand and OS version — if your phone uses a different
    // folder, find it with a file manager and add it here.
    private val candidateFolders = listOf(
        // Samsung
        "Recordings/Call",                      // Samsung (One UI 4+, incl. One UI 6)
        "Call",                                 // older Samsung
        "Recordings/Voice Recorder/Call",       // Samsung (some One UI 5/6 builds)
        // Xiaomi / Redmi / Poco
        "MIUI/sound_recorder/call_rec",         // MIUI
        "Recordings/call_rec",                  // HyperOS
        "Recordings/Call Recorder",             // HyperOS (some builds)
        "Music/Recordings/call_rec",            // HyperOS (some builds)
        "Android/media/com.android.soundrecorder/MIUI/sound_recorder/call_rec",
        "Android/media/com.miui.soundrecorder/MIUI/sound_recorder/call_rec",
        // Realme / Oppo / OnePlus (ColorOS / OxygenOS)
        "Recordings/Call Recordings",           // Realme / Oppo / OnePlus (ColorOS)
        "Music/Recordings/Call Recordings",     // Realme / Oppo (older)
        "Record/PhoneRecord",                   // OnePlus / Oppo (older)
        "Recordings/PhoneRecord",
        "Android/media/com.oneplus.dialer/Recordings",
        // Vivo / iQOO
        "Record/Call",                          // Vivo
        "Recordings/Record/Call",               // Vivo (OriginOS / Funtouch 13+)
        // Honor / Huawei
        "Sounds/CallRecord",                    // Huawei / Honor (EMUI / MagicOS)
        "Recordings/CallRecord",                // Honor (MagicOS 7+)
        "Music/Recordings/CallRecord",
        // Motorola / Nokia
        "Music/Call Recordings",
        // Third-party recorders
        "Documents/CubeCallRecorder",            // Cube ACR (saves into subfolders like All)
        // Generic
        "CallRecordings",
        "Call Recordings",
        "Recordings/Calls",
    ).distinctBy { it.lowercase() }

    private val audioExtensions = setOf("m4a", "mp3", "amr", "aac", "wav", "3gp", "ogg", "opus")

    private val root: File get() = Environment.getExternalStorageDirectory()

    /** Audio files in [dir] and one level below it — the depth every scan uses. */
    private fun scan(dir: File): List<File> =
        dir.walkTopDown()
            .maxDepth(2)
            .filter { it.isFile && it.extension.lowercase() in audioExtensions }
            .toList()

    /** How many recordings a folder holds, at the same depth the scan uses. */
    fun countRecordingsIn(dir: File): Int = scan(dir).size

    /** The folder the agent picked by hand on the Setup screen, if it still exists. */
    fun customFolder(context: Context): File? =
        ApiClient.getCustomRecordingFolder(context)?.let(::File)?.takeIf { it.isDirectory }

    /**
     * Recording folders that actually exist on this phone: the hand-picked one
     * first (so it wins when both hold the same file), then the auto-detected
     * candidates, with duplicate paths dropped.
     */
    fun foldersFound(context: Context): List<File> =
        (listOfNotNull(customFolder(context)) + candidateFolders.map { File(root, it) }.filter { it.isDirectory })
            .distinctBy { it.absolutePath }

    /**
     * The folder worth showing as "the" recording folder on the Setup screen:
     * the one holding the most recently modified audio file, or, when none of
     * them holds any audio yet, the first existing folder in priority order.
     *
     * Display only — scanning still searches every folder in [foldersFound].
     * Touches the disk, so call it off the main thread.
     */
    fun activeFolder(context: Context): File? {
        val folders = foldersFound(context)
        val newest = folders
            .mapNotNull { folder -> scan(folder).maxOfOrNull { it.lastModified() }?.let { folder to it } }
            .maxByOrNull { (_, modified) -> modified }
        return newest?.first ?: folders.firstOrNull()
    }

    /** All audio files inside the recording folders. */
    fun listRecordings(context: Context): List<File> =
        foldersFound(context).flatMap { scan(it) }.distinct()

    /**
     * Picks the recording for [call]:
     * 1. File must have been saved between call start and ~2 min after the call ended.
     * 2. Prefer files whose name contains the phone number or contact name.
     * 3. Otherwise take the one saved closest to the call's end time.
     */
    fun match(call: CallEntry, files: List<File>): File? {
        if (call.durationSec <= 0) return null // missed / unanswered calls have no recording

        val callEnd = call.startedAt + call.durationSec * 1000
        val windowStart = call.startedAt - 30_000
        val windowEnd = callEnd + 120_000
        val last10Digits = call.number.filter(Char::isDigit).takeLast(10)

        val candidates = files.filter { it.lastModified() in windowStart..windowEnd }
        if (candidates.isEmpty()) return null

        return candidates.minByOrNull { file ->
            val nameMatches =
                (last10Digits.length >= 6 && file.name.filter(Char::isDigit).contains(last10Digits)) ||
                        (call.name != null && file.name.contains(call.name, ignoreCase = true))
            val penalty = if (nameMatches) 0L else 10_000_000L
            penalty + abs(file.lastModified() - callEnd)
        }
    }
}