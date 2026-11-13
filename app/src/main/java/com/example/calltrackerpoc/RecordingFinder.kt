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

    /** [file]'s path relative to primary storage, with '/' separators. */
    private fun relativePath(file: File): String = relativePath(file, root.absolutePath)

    fun relativePath(file: File, rootPath: String): String =
        file.absolutePath.replace('\\', '/').removePrefix(rootPath.replace('\\', '/').trimEnd('/') + "/").trim('/')

    /** Cube ACR's folder itself or any folder inside it (Cube saves into subfolders like All). */
    fun isCubeFolder(folder: File?): Boolean =
        folder != null && PhoneRecordingFilter.isCubePath(relativePath(folder))

    /**
     * Only files that may belong to a phone call (see [PhoneRecordingFilter]):
     * Cube's WhatsApp files never, Cube's phone_ files only when [cubeIsPhoneFolder].
     */
    fun phoneCallFiles(files: List<File>, rootPath: String, cubeIsPhoneFolder: Boolean): List<File> =
        files.filter { PhoneRecordingFilter.isPhoneCallFile(relativePath(it, rootPath), cubeIsPhoneFolder) }

    /**
     * Phone-call recordings a folder holds, at the same depth the scan uses.
     * Used when the agent picks a phone-call folder: picking Cube's counts its phone_ files.
     */
    fun countRecordingsIn(dir: File): Int =
        phoneCallFiles(scan(dir), root.absolutePath, cubeIsPhoneFolder = true).size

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
     * the one holding the most recently modified phone-call recording, or, when
     * none of them holds any yet, the first existing folder in priority order.
     * Cube's WhatsApp recordings are never looked at, so they can't make Cube's
     * folder the phone-call folder.
     *
     * Touches the disk, so call it off the main thread.
     */
    fun activeFolder(context: Context): File? = activeAmong(foldersFound(context).map { it to scan(it) })

    private fun activeAmong(scanned: List<Pair<File, List<File>>>): File? {
        val rootPath = root.absolutePath
        val newest = scanned
            .mapNotNull { (folder, files) ->
                phoneCallFiles(files, rootPath, cubeIsPhoneFolder = true)
                    .maxOfOrNull { it.lastModified() }?.let { folder to it }
            }
            .maxByOrNull { (_, modified) -> modified }
        return newest?.first ?: scanned.firstOrNull()?.first
    }

    /**
     * Audio files that may be a phone call's recording, from all recording folders.
     * Cube's phone_ files are included only when Cube's folder is the phone-call
     * folder (picked by hand, or else the active one); Cube's WhatsApp files never.
     */
    fun listRecordings(context: Context): List<File> {
        val scanned = foldersFound(context).map { it to scan(it) }
        val phoneFolder = customFolder(context) ?: activeAmong(scanned)
        val all = scanned.flatMap { it.second }.distinct()
        return phoneCallFiles(all, root.absolutePath, cubeIsPhoneFolder = isCubeFolder(phoneFolder))
    }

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