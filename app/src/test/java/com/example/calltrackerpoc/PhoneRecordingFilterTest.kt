package com.example.calltrackerpoc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Regression: Cube's WhatsApp files must never become phone-call recordings. */
class PhoneRecordingFilterTest {

    @get:Rule val tmp = TemporaryFolder()

    private val cubeWa = "Documents/CubeCallRecorder/All/whatsapp_20261110-164539_ashin Brdgn.amr"
    private val cubePhone = "Documents/CubeCallRecorder/All/phone_20261110-153453__918943379345.amr"
    private val dialer = "Recordings/Call/Call recording Ashin_261110_164539.m4a"

    @Test fun cubeWhatsAppFile_neverForPhoneCalls() {
        assertFalse(PhoneRecordingFilter.isPhoneCallFile(cubeWa, cubeIsPhoneFolder = false))
        assertFalse(PhoneRecordingFilter.isPhoneCallFile(cubeWa, cubeIsPhoneFolder = true))
        // Even when copied somewhere else.
        assertFalse(PhoneRecordingFilter.isPhoneCallFile("Recordings/Call/whatsapp_20261110-164539_x.amr", true))
        assertFalse(PhoneRecordingFilter.isPhoneCallFile("Recordings/Call/whatsapp_20261110-164539_x.amr", false))
    }

    @Test fun cubePhoneFile_onlyWhenCubeIsThePhoneFolder() {
        assertFalse(PhoneRecordingFilter.isPhoneCallFile(cubePhone, cubeIsPhoneFolder = false))
        assertTrue(PhoneRecordingFilter.isPhoneCallFile(cubePhone, cubeIsPhoneFolder = true))
    }

    @Test fun otherCubeFiles_neverForPhoneCalls() {
        val other = "Documents/CubeCallRecorder/All/telegram_20261110-164539_x.amr"
        val plain = "Documents/CubeCallRecorder/All/note.amr"
        assertFalse(PhoneRecordingFilter.isPhoneCallFile(other, true))
        assertFalse(PhoneRecordingFilter.isPhoneCallFile(plain, true))
    }

    @Test fun dialerFiles_unchanged() {
        assertTrue(PhoneRecordingFilter.isPhoneCallFile(dialer, cubeIsPhoneFolder = false))
        assertTrue(PhoneRecordingFilter.isPhoneCallFile(dialer, cubeIsPhoneFolder = true))
        // A dialer that happens to use a prefix_date-time_ name is not a Cube app.
        assertTrue(PhoneRecordingFilter.isPhoneCallFile("Recordings/Call/Call_20261110-164539_Ashin.m4a", false))
    }

    @Test fun cubeFolderDetection() {
        assertTrue(PhoneRecordingFilter.isCubePath("Documents/CubeCallRecorder"))
        assertTrue(PhoneRecordingFilter.isCubePath("Documents/cubecallrecorder/All"))
        assertTrue(PhoneRecordingFilter.isCubePath("CubeCallRecorder/All"))
        assertFalse(PhoneRecordingFilter.isCubePath("Recordings/Call"))
    }

    // --- end to end through RecordingFinder.match, with real files ---

    private val callStart = 1_800_000_000_000L
    private val call = CallEntry(
        id = 1, number = "+91 89433 79345", name = "ashin Brdgn", type = "Outgoing",
        startedAt = callStart, durationSec = 60, simId = null,
    )

    private fun file(relative: String, modified: Long): File =
        File(tmp.root, relative).apply {
            parentFile!!.mkdirs()
            writeText("x")
            setLastModified(modified)
        }

    @Test fun match_ignoresCubeWhatsAppFile_evenWithMatchingName() {
        val end = callStart + 60_000
        // WhatsApp call to the same person right after: modified inside the phone call's window, name matches.
        val wa = file(cubeWa, end + 60_000)
        val dial = file(dialer, end + 90_000)
        val root = tmp.root.absolutePath

        for (cubeIsPhone in listOf(false, true)) {
            val files = RecordingFinder.phoneCallFiles(listOf(wa, dial), root, cubeIsPhone)
            assertEquals(dial, RecordingFinder.match(call, files))
            assertNull(RecordingFinder.match(call, RecordingFinder.phoneCallFiles(listOf(wa), root, cubeIsPhone)))
        }
        // Without the filter the WhatsApp file would win (it is why the filter exists).
        assertEquals(wa, RecordingFinder.match(call, listOf(wa, dial)))
    }

    @Test fun match_cubePhoneFile_onlyWhenCubeIsThePhoneFolder() {
        val cp = file(cubePhone, callStart + 61_000)
        val root = tmp.root.absolutePath
        assertNull(RecordingFinder.match(call, RecordingFinder.phoneCallFiles(listOf(cp), root, false)))
        assertEquals(cp, RecordingFinder.match(call, RecordingFinder.phoneCallFiles(listOf(cp), root, true)))
    }

    // --- regression: the WhatsApp privacy rules (answered-only, stuck Cube, withheld) never touch phone calls ---

    @Test fun phoneRecordings_unaffectedByWhatsAppUploadRules() {
        val end = callStart + 60_000
        // Written long after the call ended (would be "stuck" on the WhatsApp side): phone matching is unchanged.
        val cp = file(cubePhone, callStart + 61_000)
        val dial = file(dialer, end + 90_000)
        val wa = file(cubeWa, end + 60_000)
        val root = tmp.root.absolutePath
        assertEquals(cp, RecordingFinder.match(call, RecordingFinder.phoneCallFiles(listOf(cp, wa), root, true)))
        assertEquals(dial, RecordingFinder.match(call, RecordingFinder.phoneCallFiles(listOf(dial, wa), root, false)))

        // And the WhatsApp side never picks up phone_ files at all.
        val folder = cp.parentFile!!
        val waNames = com.example.calltrackerpoc.whatsapp.WhatsAppRecordings.whatsappFiles(folder).map { it.first.name }
        assertEquals(listOf(wa.name), waNames)
    }
}
