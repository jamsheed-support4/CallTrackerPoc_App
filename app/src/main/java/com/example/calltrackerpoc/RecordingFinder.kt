package com.example.calltrackerpoc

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
        "Recordings/Call",                      // Samsung (One UI 4+)
        "Call",                                 // older Samsung
        "MIUI/sound_recorder/call_rec",         // Xiaomi / Redmi / Poco
        "Recordings/Call Recordings",           // Realme / Oppo / OnePlus (ColorOS)
        "Music/Recordings/Call Recordings",     // Realme / Oppo (older)
        "Record/Call",                          // Vivo
        "Sounds/CallRecord",
        "CallRecordings",
    )

    private val audioExtensions = setOf("m4a", "mp3", "amr", "aac", "wav", "3gp", "ogg", "opus")

    private val root: File get() = Environment.getExternalStorageDirectory()

    /** Recording folders that actually exist on this phone. */
    fun foldersFound(): List<File> =
        candidateFolders.map { File(root, it) }.filter { it.isDirectory }

    /** All audio files inside the recording folders. */
    fun listRecordings(): List<File> =
        foldersFound()
            .flatMap { dir ->
                dir.walkTopDown()
                    .maxDepth(2)
                    .filter { it.isFile && it.extension.lowercase() in audioExtensions }
                    .toList()
            }
            .distinct()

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