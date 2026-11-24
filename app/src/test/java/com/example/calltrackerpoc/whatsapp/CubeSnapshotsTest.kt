package com.example.calltrackerpoc.whatsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class CubeSnapshotsTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun source(): File = tmp.newFile("whatsapp_20261110-164500_Alice.amr").apply { writeText("audio-bytes") }
    private fun dir() = File(tmp.root, CubeSnapshots.DIR)
    private fun leftovers() = dir().listFiles()?.toList().orEmpty()

    @Test fun stillWriting_uploadsSnapshotCopy_deletedAfterSuccess() {
        val src = source()
        val result = CubeSnapshots.use(src, dir(), snapshot = true) { f ->
            assertNotEquals(src, f)
            assertEquals(src.name, f.name)  // same name in the upload
            assertEquals("audio-bytes", f.readText())
            Result.success(Unit)
        }
        assertTrue(result.isSuccess)
        assertTrue(leftovers().isEmpty())
        assertTrue(src.isFile)  // Cube's file untouched
    }

    @Test fun snapshotDeletedAfterFailedUpload() {
        val result = CubeSnapshots.use(source(), dir(), snapshot = true) { Result.failure<Unit>(Exception("503")) }
        assertTrue(result.isFailure)
        assertTrue(leftovers().isEmpty())
    }

    @Test fun snapshotDeletedWhenUploadThrows() {
        try {
            CubeSnapshots.use(source(), dir(), snapshot = true) { throw IllegalStateException("boom") }
            fail("expected exception")
        } catch (_: IllegalStateException) {
        }
        assertTrue(leftovers().isEmpty())
    }

    @Test fun finishedFile_uploadedDirectly_noCopy() {
        val src = source()
        CubeSnapshots.use(src, dir(), snapshot = false) { f -> assertSame(src, f) }
        assertFalse(dir().exists())
    }

    @Test fun leftoverSnapshots_clearedOnNextSync() {
        dir().mkdirs()
        File(dir(), "a.amr").writeText("x")
        File(dir(), "b.m4a").writeText("y")
        assertEquals(2, CubeSnapshots.clear(dir()))
        assertTrue(leftovers().isEmpty())
        assertEquals(0, CubeSnapshots.clear(File(tmp.root, "missing")))
    }

    @Test fun needsSnapshot_onlyWhileStillWritten() {
        val now = 1_800_000_000_000L
        assertTrue(CubeSnapshots.needsSnapshot(now - 1_000, now))
        assertFalse(CubeSnapshots.needsSnapshot(now - CubeSnapshots.STILL_WRITING_MS, now))
    }
}
