package com.example.calltrackerpoc

import android.net.Uri
import android.os.Environment
import android.provider.DocumentsContract
import java.io.File

/**
 * Turns the folder the system picker returns into a plain filesystem path.
 *
 * The app's recording scan is File-based (it runs in the background worker,
 * where a SAF permission grant isn't convenient), so a picked folder is only
 * usable once it maps onto primary shared storage. Anything else is refused
 * with a reason the agent can act on, and nothing is saved.
 */
object RecordingFolderPicker {

    sealed interface Outcome {
        /** Usable folder: [path] exists and holds [recordingCount] audio files. */
        data class Ok(val folder: File, val recordingCount: Int) : Outcome
        /** Not usable. [message] explains why, in words an agent understands. */
        data class Rejected(val message: String) : Outcome
    }

    // Folders no app can read without being their owner, so a recording there
    // would never upload even though the picker happily returns it.
    private val blockedPrefixes = listOf("Android/data", "Android/obb")

    fun resolve(treeUri: Uri): Outcome {
        val docId = try {
            DocumentsContract.getTreeDocumentId(treeUri)
        } catch (e: IllegalArgumentException) {
            null
        } ?: return Outcome.Rejected("Couldn't read that folder. Please pick a folder in your phone's internal storage.")

        val volume = docId.substringBefore(':', "")
        val relative = docId.substringAfter(':', "").trim('/')

        if (!volume.equals("primary", ignoreCase = true)) {
            return Outcome.Rejected(
                "That folder isn't on this phone's internal storage. " +
                    "Please pick a folder in internal storage, not an SD card or USB drive."
            )
        }
        if (relative.isEmpty()) {
            return Outcome.Rejected("Please pick the recordings folder itself, not the whole storage.")
        }
        if (blockedPrefixes.any { relative.equals(it, true) || relative.startsWith("$it/", true) }) {
            return Outcome.Rejected(
                "Folders inside Android/data can't be read by other apps. " +
                    "Please choose a folder outside it, or change your recorder's save location."
            )
        }

        val folder = File(Environment.getExternalStorageDirectory(), relative)
        if (!folder.isDirectory) {
            return Outcome.Rejected("That folder couldn't be opened on this phone. Please pick another one.")
        }

        return Outcome.Ok(folder, RecordingFinder.countRecordingsIn(folder))
    }
}
