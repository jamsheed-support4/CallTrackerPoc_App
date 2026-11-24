package com.example.calltrackerpoc.whatsapp

import com.example.calltrackerpoc.whatsapp.CubeUploadPolicy.MAX_RETRY_MS
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Privacy rules: which Cube WhatsApp audio may ever leave the phone. */
class CubeUploadPolicyTest {

    private val now = 1_800_000_000_000L
    private val hour = 3_600_000L

    private fun call(
        direction: String = "outgoing",
        durationSec: Long = 60,
        cubeOnly: Boolean = false,
    ) = WaCallCandidate("A", "Alice", null, direction, now - hour, now - hour + 5_000, durationSec, true, cubeOnly)

    private fun decide(
        state: String = WhatsAppStore.RECORDING_PENDING,
        firstSeen: Long = now - hour,
        call: WaCallCandidate? = call(),
        trackingOn: Boolean = true,
        access: Boolean = true,
        queued: Boolean = false,
        wants: Boolean? = true,
        fileExists: Boolean = true,
        at: Long = now,
    ) = CubeUploadPolicy.decide(state, firstSeen, call, trackingOn, access, queued, wants, fileExists, at)

    // Rule 1: only files matched to an ANSWERED notification call are uploaded.

    @Test fun answeredNotificationCall_uploads() {
        assertEquals(CubeUpload.Upload, decide())
        assertEquals(CubeUpload.Upload, decide(call = call(direction = "incoming")))
        assertEquals(CubeUpload.Upload, decide(wants = null))  // server didn't say
    }

    @Test fun cubeOnlyCall_withheld() {
        assertTrue(decide(call = call(direction = "unknown", cubeOnly = true)) is CubeUpload.Withhold)
    }

    @Test fun missedOrUnansweredCall_withheld() {
        assertTrue(decide(call = call(direction = "missed", durationSec = 0)) is CubeUpload.Withhold)
        assertTrue(decide(call = call(direction = "missed", durationSec = 30)) is CubeUpload.Withhold)
        assertTrue(decide(call = call(direction = "outgoing", durationSec = 0)) is CubeUpload.Withhold)
        assertTrue(decide(call = call(direction = "incoming", durationSec = 0)) is CubeUpload.Withhold)
    }

    @Test fun callNoLongerKnown_withheld() {
        assertTrue(decide(call = null) is CubeUpload.Withhold)
    }

    @Test fun pendingFromOlderVersionOnCubeOnlyCall_withheldEvenWhenEverythingElseIsOn() {
        // v1.3.2 stored Cube-only files as pending: they must not upload after the update.
        assertTrue(decide(call = call(direction = "unknown", cubeOnly = true), wants = true) is CubeUpload.Withhold)
    }

    // Rule 2: tracking off / no notification access → no Cube WhatsApp audio, held (option a).

    @Test fun trackingOff_held() {
        assertTrue(decide(trackingOn = false) is CubeUpload.Hold)
    }

    @Test fun noNotificationAccess_held() {
        assertTrue(decide(access = false) is CubeUpload.Hold)
        assertTrue(decide(trackingOn = false, access = false) is CubeUpload.Hold)
    }

    @Test fun accessBackWithin7Days_uploads_after7Days_dropped() {
        val firstSeen = now - 6 * 24 * hour
        assertTrue(decide(firstSeen = firstSeen, access = false) is CubeUpload.Hold)
        assertEquals(CubeUpload.Upload, decide(firstSeen = firstSeen, access = true))
        assertTrue(decide(firstSeen = now - MAX_RETRY_MS - 1, access = true) is CubeUpload.Drop)
        assertTrue(decide(firstSeen = now - MAX_RETRY_MS - 1, access = false) is CubeUpload.Drop)
    }

    @Test fun offAndUnanswered_stillWithheldNotHeld() {
        // Never becomes uploadable later.
        assertTrue(decide(call = call(direction = "missed", durationSec = 0), access = false) is CubeUpload.Withhold)
    }

    // Unchanged rules.

    @Test fun callStillQueued_held() {
        assertTrue(decide(queued = true) is CubeUpload.Hold)
    }

    @Test fun serverDoesntWant_orFileGone_dropped() {
        assertTrue(decide(wants = false) is CubeUpload.Drop)
        assertTrue(decide(fileExists = false) is CubeUpload.Drop)
    }

    // Rule 4: never re-uploaded after a 2xx.

    @Test fun uploaded_neverUploadedAgain() {
        assertEquals(CubeUpload.Upload, decide())
        // After a 2xx the record is marked uploaded: nothing sends it again, even with everything on.
        assertEquals(CubeUpload.Skip, decide(state = WhatsAppStore.RECORDING_UPLOADED))
        assertEquals(CubeUpload.Skip, decide(state = WhatsAppStore.RECORDING_UPLOADED, firstSeen = now - MAX_RETRY_MS - 1))
    }

    @Test fun onlyPendingIsEverSent() {
        val others = listOf(
            WhatsAppStore.RECORDING_UPLOADED, WhatsAppStore.RECORDING_DROPPED, WhatsAppStore.RECORDING_FRAGMENT,
            WhatsAppStore.RECORDING_UNANSWERED, WhatsAppStore.RECORDING_EMPTY, WhatsAppStore.RECORDING_WITHHELD,
        )
        for (s in others) assertEquals(s, CubeUpload.Skip, decide(state = s))
    }
}
