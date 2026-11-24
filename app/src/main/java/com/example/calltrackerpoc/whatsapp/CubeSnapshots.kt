package com.example.calltrackerpoc.whatsapp

import java.io.File

/**
 * Copies of Cube files that are still being written (stuck Cube, used at the
 * 30-minute limit): the upload declares the file's length up front, so a file
 * that keeps growing is sent as a snapshot of its current bytes instead. Every
 * snapshot is deleted after its upload attempt, whatever the outcome, and any
 * left behind (e.g. the process was killed mid-upload) on the next sync.
 */
object CubeSnapshots {

    const val DIR = "cube_snapshots"

    /** Written within this long: may still grow, so it's uploaded from a snapshot. */
    const val STILL_WRITING_MS = CubeMatcher.SETTLE_MS

    fun needsSnapshot(lastModified: Long, now: Long): Boolean = now - lastModified < STILL_WRITING_MS

    /** Deletes every leftover snapshot in [dir]. Returns how many were removed. */
    fun clear(dir: File): Int =
        dir.listFiles()?.count { it.isFile && it.delete() } ?: 0

    /**
     * Runs [block] with [source] itself, or with a snapshot copy of its current
     * bytes in [dir] when [snapshot] is set; the snapshot is deleted afterwards,
     * also when [block] fails or throws.
     */
    inline fun <T> use(source: File, dir: File, snapshot: Boolean, block: (File) -> T): T {
        if (!snapshot) return block(source)
        dir.mkdirs()
        val copy = File(dir, source.name)
        try {
            source.copyTo(copy, overwrite = true)
            return block(copy)
        } finally {
            copy.delete()
        }
    }
}
