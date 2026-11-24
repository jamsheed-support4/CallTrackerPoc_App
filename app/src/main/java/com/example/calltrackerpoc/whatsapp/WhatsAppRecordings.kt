package com.example.calltrackerpoc.whatsapp

import android.content.Context
import android.media.MediaMetadataRetriever
import android.os.Environment
import android.util.Log
import com.example.calltrackerpoc.ApiClient
import com.example.calltrackerpoc.Consent
import com.example.calltrackerpoc.CubeApp
import com.example.calltrackerpoc.CubeFileParser
import com.example.calltrackerpoc.hasAllFilesAccess
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Cube ACR recordings of WhatsApp calls: settings, Cube's folder, matching each
 * new `whatsapp_` file to a WhatsApp call (or a Cube-only call), and uploading
 * it by the call's client_key. Separate from phone-call recordings: only
 * `whatsapp_` files from Cube's folder are used here, and they are never used
 * for phone calls (see PhoneRecordingFilter).
 *
 * Files are read with the existing All files access.
 */
object WhatsAppRecordings {

    private const val TAG = "WhatsAppRecordings"
    private const val PREFS = "whatsapp_tracking"
    private const val ENABLED = "cube_recording_enabled"
    private const val SINCE = "cube_recording_since"
    private const val FOLDER = "cube_folder"

    /** Known Cube ACR save locations, in the order they're tried (case-insensitive). */
    private val AUTO_FOLDERS = listOf(
        "Documents/CubeCallRecorder/All",
        "Documents/CubeCallRecorder",
        "CubeCallRecorder/All",
        "CubeCallRecorder",
    )
    private val audioExtensions = setOf("m4a", "mp3", "amr", "aac", "wav", "3gp", "ogg", "opus")
    private val loggedPrefixes: MutableSet<String> = ConcurrentHashMap.newKeySet()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- settings ----------

    /** "Record WhatsApp calls (Cube ACR)" (device-level, default off). */
    fun isEnabled(context: Context): Boolean = prefs(context).getBoolean(ENABLED, false)

    /** Switching on starts from now: Cube files from before that are never used. */
    fun setEnabled(context: Context, enabled: Boolean) {
        val edit = prefs(context).edit().putBoolean(ENABLED, enabled)
        if (enabled && !isEnabled(context)) edit.putLong(SINCE, System.currentTimeMillis())
        edit.commit()
    }

    /** Only Cube files with a timestamp at or after this are used. */
    fun since(context: Context): Long = prefs(context).getLong(SINCE, Long.MAX_VALUE)

    /** A different agent connected: their recordings start from now (handled files are cleared with the store). */
    fun onAgentChanged(context: Context) {
        prefs(context).edit().putLong(SINCE, System.currentTimeMillis()).commit()
    }

    // ---------- Cube's folder ----------

    /** The folder picked by hand for Cube's WhatsApp recordings (as stored, even if gone). */
    fun customFolderPath(context: Context): String? =
        prefs(context).getString(FOLDER, null)?.takeIf { it.isNotBlank() }

    fun setCustomFolder(context: Context, path: String?) {
        val edit = prefs(context).edit()
        if (path.isNullOrBlank()) edit.remove(FOLDER) else edit.putString(FOLDER, path)
        edit.commit()
    }

    /** First known location holding whatsapp_ files, else the first that exists. Touches the disk. */
    fun autoFolder(): File? {
        val root = Environment.getExternalStorageDirectory()
        val existing = AUTO_FOLDERS.mapNotNull { resolveIgnoringCase(root, it) }.distinctBy { it.absolutePath }
        return existing.firstOrNull { whatsappFiles(it).isNotEmpty() } ?: existing.firstOrNull()
    }

    /** The picked folder when it still exists, else the automatic one. */
    fun folder(context: Context): File? =
        customFolderPath(context)?.let(::File)?.takeIf { it.isDirectory } ?: autoFolder()

    /** Cube WhatsApp recordings in [folder] and one level below it. */
    fun whatsappFiles(folder: File): List<Pair<File, CubeFileSeen>> =
        folder.walkTopDown().maxDepth(2)
            .filter { it.isFile && it.extension.lowercase() in audioExtensions }
            .mapNotNull { f ->
                val parsed = CubeFileParser.parse(f.name) ?: return@mapNotNull null
                if (parsed.app == CubeApp.OTHER && loggedPrefixes.add(parsed.prefix.lowercase())) {
                    Log.i(TAG, "Ignoring Cube recordings with unknown prefix \"${parsed.prefix}\"")
                }
                if (!CubeMatcher.isWhatsApp(parsed.app)) return@mapNotNull null
                f to CubeFileSeen(f.name, f.lastModified(), f.length(), parsed)
            }
            .toList()

    private fun resolveIgnoringCase(root: File, relative: String): File? {
        var dir = root
        for (segment in relative.split('/')) {
            val exact = File(dir, segment)
            dir = if (exact.isDirectory) exact
            else dir.listFiles()?.firstOrNull { it.isDirectory && it.name.equals(segment, ignoreCase = true) }
                ?: return null
        }
        return dir
    }

    // ---------- reported state ----------

    /** recording_sources.whatsapp_recording: switched on and Cube's folder is readable. Touches the disk. */
    fun isReportedOn(context: Context): Boolean =
        isEnabled(context) && hasAllFilesAccess(context) && folder(context)?.canRead() == true

    /**
     * recording_sources.whatsapp_notifications_suspect: in the last 24 h, 2+ Cube
     * WhatsApp recordings had no notification call although tracking was on with
     * notification access, and both still are.
     */
    fun notificationsSuspect(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (!isEnabled(context) || !WhatsAppTracking.isEnabled(context) ||
            !WhatsAppTracking.hasNotificationAccess(context)) return false
        val marks = WhatsAppStore.cubeState(context).fallbacks.map { it.at to it.counted }
        return CubeMatcher.notificationsSuspect(marks, now)
    }

    // ---------- matching ----------

    /**
     * Pairs new Cube WhatsApp files with WhatsApp calls, or makes Cube-only calls
     * for files nothing matched within 5 minutes; never while the tracker has a
     * call with that contact in progress. Several files of one call: the longest
     * with audio is attached, the rest are recorded as fragments (empty files are
     * never attached). Files of at most 90 s that match a missed or unanswered (0 s)
     * call are Cube's ringing recordings: never uploaded, never Cube-only calls;
     * longer ones become Cube-only calls (and go in the debug log). Cube-only calls sync
     * their metadata only: their audio is withheld, never uploaded. A file Cube is still
     * writing 2 min after its call ended goes in the debug log and waits until it stops
     * growing, at most 30 min after the call ended. Returns true while a file
     * is still waiting for its call (the caller schedules another run soon).
     * Runs under WhatsAppSync's lock; touches the disk.
     */
    fun process(context: Context, now: Long = System.currentTimeMillis()): Boolean {
        if (!isEnabled(context) || !hasAllFilesAccess(context)) return false
        if (ApiClient.getToken(context) == null || !Consent.isAcknowledged(context)) return false
        val folder = folder(context) ?: return false
        val state = WhatsAppStore.cubeState(context)
        // Audio length picks the longest of a call's files: read it only for new, finished files.
        val found = whatsappFiles(folder).map { (file, seen) ->
            val fresh = seen.name !in state.files && seen.size > 0 && now - seen.lastModified >= CubeMatcher.SETTLE_MS
            file to if (fresh) seen.copy(durationMs = durationMs(file)) else seen
        }
        if (found.isEmpty()) return false
        val paths = found.associate { (file, seen) -> seen.name to file }

        // Fragments / empty files alone don't give a call its recording: a later file with audio may still attach.
        val taken = state.files.values
            .filter { it.state != WhatsAppStore.RECORDING_FRAGMENT && it.state != WhatsAppStore.RECORDING_EMPTY }
            .map { it.clientKey }.toSet()
        val calls = WhatsAppStore.allCalls(context).map { c ->
            WaCallCandidate(
                clientKey = c.clientKey,
                contact = c.contact,
                phone = c.phone,
                direction = c.direction,
                startedAt = c.startedAt,
                connectedAt = c.connectedAt,
                durationSec = c.durationSec,
                hasRecording = c.clientKey in taken || c.source == WhatsAppStore.SOURCE_CUBE,
                cubeOnly = c.source == WhatsAppStore.SOURCE_CUBE,
            )
        }
        val inProgress = WhatsAppStore.activeCalls(context).map { WaCallInProgress(it.contact, it.startedAt, it.connectedAt) }
        val since = since(context)
        val seenFiles = found.map { it.second }
        val growth = CubeMatcher.observe(seenFiles, state.growth, state.files.keys, since, now).toMutableMap()
        val plan = CubeMatcher.plan(seenFiles, calls, state.files.keys, since, now, inProgress, growth)
        // Just written (the call ended moments ago), or its size changed since last run: look again shortly.
        val settling = found.any { (_, s) ->
            s.name in growth && (now - s.lastModified < CubeMatcher.SETTLE_MS ||
                growth[s.name]?.changedAt?.let { now - it < CubeMatcher.STABLE_MS } == true)
        }

        // Counts toward "notifications may be off" only when the listener should have seen the call.
        val counted = WhatsAppTracking.isEnabled(context) && WhatsAppTracking.hasNotificationAccess(context)
        val records = mutableMapOf<String, WhatsAppStore.CubeRecord>()
        val fallbackCalls = mutableListOf<WhatsAppStore.QueuedCall>()
        val marks = mutableListOf<WhatsAppStore.FallbackMark>()
        var waiting = settling
        // "Cube still recording after call ended", once per file.
        fun noteStuck(seen: CubeFileSeen, clientKey: String) {
            val g = growth[seen.name] ?: CubeGrowth(seen.size)
            if (g.noted) return
            growth[seen.name] = g.copy(noted = true)
            val msg = "Cube still recording after call ended: ${seen.name} (WhatsApp call $clientKey)"
            Log.w(TAG, msg)
            WhatsAppDebugLog.note(context, msg, now)
        }
        for ((seen, decision) in plan) {
            val file = paths.getValue(seen.name)
            when (decision) {
                is CubeDecision.Attach -> {
                    if (decision.stuck) noteStuck(seen, decision.clientKey)
                    records[seen.name] = record(decision.clientKey, file, now)
                    Log.i(TAG, "Cube recording ${seen.name} (${seen.audioMs / 1000}s) -> WhatsApp call ${decision.clientKey}" +
                        if (decision.stuck) " (Cube was stuck recording)" else "")
                }
                is CubeDecision.StillRecording -> {
                    noteStuck(seen, decision.clientKey)
                    waiting = true
                }
                is CubeDecision.Fragment -> {
                    records[seen.name] = WhatsAppStore.CubeRecord(
                        decision.clientKey, file.absolutePath, WhatsAppStore.RECORDING_FRAGMENT, now,
                    )
                    Log.i(TAG, "Cube recording ${seen.name} (${seen.audioMs / 1000}s): fragment of ${decision.clientKey}, not uploaded")
                }
                is CubeDecision.Unanswered -> {
                    records[seen.name] = WhatsAppStore.CubeRecord(
                        decision.clientKey, file.absolutePath, WhatsAppStore.RECORDING_UNANSWERED, now,
                    )
                    Log.i(TAG, "Cube recording ${seen.name} (${seen.audioMs / 1000}s): ringing of unanswered call ${decision.clientKey}, not uploaded")
                }
                is CubeDecision.Empty -> {
                    records[seen.name] = WhatsAppStore.CubeRecord(
                        decision.clientKey, file.absolutePath, WhatsAppStore.RECORDING_EMPTY, now,
                    )
                    Log.i(TAG, "Cube recording ${seen.name}: no audio, not attached to ${decision.clientKey}")
                }
                // The call's end queues a sync: no need to poll.
                CubeDecision.WaitForCall -> Unit
                // Cube-only call: its metadata syncs, its audio is never sent (the server withholds it).
                CubeDecision.Fallback -> {
                    val call = fallbackCall(context, seen, file)
                    fallbackCalls += call
                    records[seen.name] = withheld(call.clientKey, file, now)
                    marks += WhatsAppStore.FallbackMark(now, counted)
                    Log.i(TAG, "Cube recording ${seen.name}: no notification call, Cube-only call ${call.clientKey} (audio not uploaded)")
                }
                // Too long to be ringing (Cube stuck recording?): kept as a Cube-only call (metadata only),
                // not counted toward "notifications may be off" (the notification call did arrive).
                is CubeDecision.LongOnUnanswered -> {
                    val call = fallbackCall(context, seen, file)
                    fallbackCalls += call
                    records[seen.name] = withheld(call.clientKey, file, now)
                    val msg = "Cube recording ${seen.name} (${seen.audioMs / 1000}s) matched unanswered/missed call " +
                        "${decision.clientKey} but is longer than ${CubeMatcher.MAX_RINGING_MS / 1000}s: " +
                        "Cube-only call ${call.clientKey}, audio not uploaded"
                    Log.w(TAG, msg)
                    WhatsAppDebugLog.note(context, msg, now)
                }
                CubeDecision.Wait -> waiting = true
            }
        }
        // Calls first: a crash in between reprocesses the file, and the stable key dedupes.
        if (fallbackCalls.isNotEmpty()) WhatsAppStore.enqueue(context, fallbackCalls)
        val nextGrowth = growth - records.keys
        if (records.isNotEmpty() || nextGrowth != state.growth) {
            WhatsAppStore.updateCube(context, now) {
                it.copy(files = it.files + records, fallbacks = it.fallbacks + marks, growth = nextGrowth)
            }
        }
        return waiting
    }

    private fun record(clientKey: String, file: File, now: Long) =
        WhatsAppStore.CubeRecord(clientKey, file.absolutePath, WhatsAppStore.RECORDING_PENDING, now)

    private fun withheld(clientKey: String, file: File, now: Long) =
        WhatsAppStore.CubeRecord(clientKey, file.absolutePath, WhatsAppStore.RECORDING_WITHHELD, now)

    private fun fallbackCall(context: Context, seen: CubeFileSeen, file: File): WhatsAppStore.QueuedCall {
        val p = seen.parsed
        val contact = p.contactName ?: p.phoneRaw ?: "Unknown"
        return WhatsAppStore.QueuedCall(
            clientKey = CubeMatcher.fallbackClientKey(seen.name, seen.size),
            pkg = if (p.app == CubeApp.WHATSAPP_BUSINESS) "com.whatsapp.w4b" else "com.whatsapp",
            contact = contact,
            direction = "unknown",
            startedAt = p.startedAt,
            durationSec = seen.audioMs / 1000,
            phone = p.phoneRaw?.trim() ?: WhatsAppTracking.phoneFor(context, contact),
            connectedAt = p.startedAt,
            source = WhatsAppStore.SOURCE_CUBE,
        )
    }

    private fun durationMs(file: File): Long? {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(file.absolutePath)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read duration of ${file.name}: $e")
            null
        } finally {
            try { r.release() } catch (_: Exception) {}
        }
    }

    // ---------- upload ----------

    /** Stores need_recording_keys from a /calls/batch page (null = the server didn't say). */
    fun recordNeed(context: Context, pageKeys: Collection<String>, needKeys: Set<String>?) {
        if (needKeys == null || pageKeys.isEmpty()) return
        WhatsAppStore.updateCube(context) { s -> s.copy(need = s.need + pageKeys.associateWith { it in needKeys }) }
    }

    /**
     * Uploads matched recordings whose call is already on the server, by
     * [CubeUploadPolicy]: only files of answered notification calls, only while
     * WhatsApp tracking is on with notification access (otherwise they're held, up
     * to 7 days); Cube-only / unanswered calls → withheld; the server doesn't want
     * one, file gone, or 4xx → dropped; other failures retry next run, for up to
     * 7 days. A 2xx marks it uploaded: it's never sent again. A file Cube is still
     * writing is sent as a snapshot copy, deleted after the attempt.
     * Returns the number uploaded, or UnauthorizedException (phone disconnected).
     */
    suspend fun uploadPending(context: Context, deviceId: String, now: Long = System.currentTimeMillis()): Result<Int> {
        val snapshots = File(context.cacheDir, CubeSnapshots.DIR)
        // Left behind by an upload that never finished (process killed).
        CubeSnapshots.clear(snapshots).let { if (it > 0) Log.i(TAG, "Removed $it leftover recording snapshot(s)") }
        if (!hasAllFilesAccess(context)) return Result.success(0)  // can't read the files: try later
        val state = WhatsAppStore.cubeState(context)
        val pending = state.files.filterValues { it.state == WhatsAppStore.RECORDING_PENDING }
        if (pending.isEmpty()) return Result.success(0)
        val queued = WhatsAppStore.queue(context).map { it.clientKey }.toSet()
        val calls = WhatsAppStore.allCalls(context).associateBy { it.clientKey }
        val trackingOn = WhatsAppTracking.isEnabled(context)
        val access = WhatsAppTracking.hasNotificationAccess(context)

        val updates = mutableMapOf<String, String>()
        var uploaded = 0
        var failure: Throwable? = null
        for ((name, r) in pending) {
            val file = File(r.path)
            val call = calls[r.clientKey]?.let { c ->
                WaCallCandidate(
                    clientKey = c.clientKey, contact = c.contact, phone = c.phone, direction = c.direction,
                    startedAt = c.startedAt, connectedAt = c.connectedAt, durationSec = c.durationSec,
                    hasRecording = true, cubeOnly = c.source == WhatsAppStore.SOURCE_CUBE,
                )
            }
            val decision = CubeUploadPolicy.decide(
                state = r.state, firstSeen = r.firstSeen, call = call,
                trackingOn = trackingOn, notificationAccess = access,
                callQueued = r.clientKey in queued, serverWants = state.need[r.clientKey],
                fileExists = file.isFile, now = now,
            )
            when (decision) {
                CubeUpload.Upload -> Unit
                CubeUpload.Skip, is CubeUpload.Hold -> continue
                is CubeUpload.Withhold -> {
                    updates[name] = WhatsAppStore.RECORDING_WITHHELD
                    Log.i(TAG, "Not uploading $name: ${decision.reason}")
                    continue
                }
                is CubeUpload.Drop -> {
                    updates[name] = WhatsAppStore.RECORDING_DROPPED
                    Log.i(TAG, "Dropping $name: ${decision.reason}")
                    continue
                }
            }
            val result = try {
                CubeSnapshots.use(file, snapshots, CubeSnapshots.needsSnapshot(file.lastModified(), now)) {
                    ApiClient.uploadWhatsAppRecording(context, deviceId, r.clientKey, it)
                }
            } catch (e: java.io.IOException) {
                Result.failure(e)  // couldn't copy the snapshot: retry next run
            }
            val e = result.exceptionOrNull()
            when {
                e == null -> {
                    updates[name] = WhatsAppStore.RECORDING_UPLOADED
                    uploaded++
                }
                e is ApiClient.UnauthorizedException -> { failure = e; break }
                e is ApiClient.UploadRejectedException -> {
                    updates[name] = WhatsAppStore.RECORDING_DROPPED
                    Log.w(TAG, "Server refused $name (${e.code}); not retrying")
                }
                else -> Log.w(TAG, "Upload of $name failed, will retry: ${e.message}")
            }
        }
        if (updates.isNotEmpty()) {
            WhatsAppStore.updateCube(context, now) { s ->
                s.copy(files = s.files.mapValues { (n, r) -> updates[n]?.let { r.copy(state = it) } ?: r })
            }
        }
        if (uploaded > 0) Log.i(TAG, "Uploaded $uploaded WhatsApp recording(s)")
        return failure?.let { Result.failure(it) } ?: Result.success(uploaded)
    }
}
