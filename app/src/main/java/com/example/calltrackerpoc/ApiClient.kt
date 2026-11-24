package com.example.calltrackerpoc

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.TimeUnit
import okhttp3.MultipartBody
import java.io.File
import okhttp3.RequestBody.Companion.asRequestBody
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import com.example.calltrackerpoc.whatsapp.WhatsAppRecordings
import com.example.calltrackerpoc.whatsapp.WhatsAppStore

object ApiClient {



    // Backend base URL, injected at build time (buildConfigField in app/build.gradle.kts).
    private val BASE_URL = BuildConfig.BASE_URL

    // The Render free-tier backend sleeps when idle and takes ~30–60s to wake.
    // OkHttp's 10s defaults would fail the first request after a cold start.
    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    // --- token / session storage on the phone ---
    // Everything lives in an encrypted prefs file (key held in the Android Keystore).
    // The old plain file is only read once, to migrate existing installs.
    private const val PLAIN_PREFS = "call_tracker"
    private const val SECURE_PREFS = "call_tracker_secure"
    private const val TAG = "ApiClient"

    @Volatile private var cachedPrefs: SharedPreferences? = null

    private fun prefs(context: Context): SharedPreferences =
        cachedPrefs ?: synchronized(this) {
            cachedPrefs ?: openPrefs(context.applicationContext).also { cachedPrefs = it }
        }

    // Never throws. If the keystore misbehaves (some OEM devices), falls back to the
    // plain file so the app still starts; the next launch retries encryption and
    // migrates whatever was written in the meantime.
    private fun openPrefs(app: Context): SharedPreferences {
        val plain = app.getSharedPreferences(PLAIN_PREFS, Context.MODE_PRIVATE)
        val secure = try {
            createEncryptedPrefs(app).also { it.all }  // read once so a bad key fails here
        } catch (e: Exception) {
            Log.e(TAG, "Encrypted prefs unavailable, using plain storage this run", e)
            return plain
        }
        return try {
            if (migrate(plain, secure)) secure else plain
        } catch (e: Exception) {
            // Old values are still in the plain file: use it this run, retry next launch.
            Log.e(TAG, "Prefs migration failed, using plain storage this run", e)
            plain
        }
    }

    @Suppress("DEPRECATION")  // still the standard drop-in encrypted SharedPreferences
    private fun createEncryptedPrefs(app: Context): SharedPreferences {
        val masterKey = MasterKey.Builder(app)
            .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
            .build()
        return EncryptedSharedPreferences.create(
            app,
            SECURE_PREFS,
            masterKey,
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    }

    // Read old -> write encrypted (committed) -> remove old, so agents already
    // logged in stay logged in and keep their watermark. Plain values win: they
    // only exist before migration or from a fallback run, so they are the newest.
    // Returns false if the encrypted write failed (old values left untouched).
    private fun migrate(plain: SharedPreferences, secure: SharedPreferences): Boolean {
        val old = plain.all
        if (old.isNotEmpty()) {
            val e = secure.edit()
            for ((key, value) in old) {
                when (value) {
                    is String -> e.putString(key, value)
                    is Long -> e.putLong(key, value)
                    is Int -> e.putInt(key, value)
                    is Boolean -> e.putBoolean(key, value)
                    is Float -> e.putFloat(key, value)
                }
            }
            if (!e.commit()) return false  // keep the plain copy; retry next launch
            plain.edit().clear().commit()
            Log.i(TAG, "Migrated ${old.size} values to encrypted prefs")
        }
        // Installs from before the last-agent rule: the logged-in agent counts as the
        // last agent, so their next connect (e.g. after a 401/403) keeps the watermark.
        if (secure.getString("last_agent_id", null) == null) {
            secure.getString("user_id", null)?.let {
                secure.edit().putString("last_agent_id", it).commit()
            }
        }
        return true
    }

    fun getToken(context: Context): String? =
        prefs(context).getString("token", null)

    fun getUserId(context: Context): String? =
        prefs(context).getString("user_id", null)

    /** The code belongs to an account that isn't an agent. Nothing was saved. */
    class NotAgentException(val role: String) : Exception("This app is for agents. Admins use the dashboard.")

    /** 401 from /devices/connect: unknown code, or the agent is disabled. */
    class InvalidCodeException : Exception("Invalid or inactive connect code")

    /** 429 from /devices/connect: the per-IP rate limit kicked in. */
    class TooManyAttemptsException : Exception("Too many attempts")

    // --- admin disconnect (server answered 401/403 on an authenticated request) ---
    // Agents can't disconnect themselves; the admin does it by disabling the agent,
    // regenerating the connect code, or connecting the account on another phone.
    // The server then rejects this phone's token with 401 or 403.
    class UnauthorizedException : Exception("Disconnected by admin")

    // Bumped whenever the session is invalidated, so the UI can switch to Connect.
    private val _sessionExpired = MutableStateFlow(0)
    val sessionExpired: StateFlow<Int> = _sessionExpired

    private fun isUnauthorized(code: Int): Boolean = code == 401 || code == 403

    // Stored flag (key name kept from older versions) so the UI shows the admin
    // message next time it opens, even when the background worker hit the 401/403.
    private const val ADMIN_DISCONNECTED = "session_expired"

    // Drops only the login (token/user/role) and sets the flag. Also cancels the
    // periodic sync so nothing keeps retrying with a dead token; the next connect
    // schedules it again. Keeps device_id and the last_synced_id watermark so the
    // same agent resumes where they left off.
    private fun onUnauthorized(context: Context, code: Int) {
        prefs(context).edit()
            .remove("token")
            .remove("user_id")
            .remove("role")
            .putBoolean(ADMIN_DISCONNECTED, true)
            .commit()
        Log.w(TAG, "Server answered $code: token cleared, phone disconnected by admin")
        try {
            SyncScheduler.stop(context.applicationContext)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't cancel background sync after disconnect", e)
        }
        _sessionExpired.value++
    }

    /** True after the server rejected this phone's token (until the next connect). */
    fun isDisconnectedByAdmin(context: Context): Boolean =
        prefs(context).getBoolean(ADMIN_DISCONNECTED, false)

    private val JSON = "application/json; charset=utf-8".toMediaType()

    // --- connect: pairs this phone with an agent's connect code ---
    // Public endpoint, no email or password. The returned token is bound to the
    // device row the server creates/rotates here, so connecting the same account
    // on another phone makes this phone's token 401/403.
    // The code is sent as typed: the backend normalises case and separators.
    suspend fun connect(context: Context, code: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val device = JSONObject().apply {
                    put("brand", android.os.Build.MANUFACTURER)
                    put("model", android.os.Build.MODEL)
                    put("android_version", android.os.Build.VERSION.RELEASE)
                    // Which SIM is tracked isn't known without reading the call log,
                    // which needs a permission the agent may not have granted yet.
                    put("tracked_sim_id", JSONObject.NULL)
                    put("recording_sources", RecordingSources.json(context))
                }
                val payload = JSONObject().apply {
                    put("connect_code", code)
                    put("device", device)
                }

                val request = Request.Builder()
                    .url("$BASE_URL/devices/connect")
                    .post(payload.toString().toRequestBody(JSON))
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (response.code == 401)
                        return@withContext Result.failure(InvalidCodeException())
                    if (response.code == 429)
                        return@withContext Result.failure(TooManyAttemptsException())
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            Exception("Connect failed (${response.code})")
                        )
                    }
                    val json = JSONObject(text)
                    val token = json.getString("access_token")
                    val user = json.getJSONObject("user")
                    val role = user.optString("role", "")

                    // Only agents may use the app. Admins and any other/missing role are
                    // rejected and nothing is saved.
                    if (role != "agent") {
                        return@withContext Result.failure(NotAgentException(role))
                    }

                    val userId = user.getString("id")
                    val deviceId = json.getString("device_id")
                    val p = prefs(context)
                    val edit = p.edit()
                        .putString("token", token)
                        .putString("user_id", userId)
                        .putString("role", role)
                        // The server's device row is this phone's device id from now on;
                        // nothing needs to call /devices/register.
                        .putString("device_id", deviceId)
                        .remove(ADMIN_DISCONNECTED)
                        .remove("device_disconnected")  // pre-1.2.0 flag, no longer used
                    // Sync marker rules:
                    //  - same agent with an existing marker: keep it, so calls made while
                    //    disconnected still sync;
                    //  - different agent: drop it and start from now, so nobody gets the
                    //    previous agent's calls (resume_from is not used);
                    //  - no marker for this agent (fresh install, cleared data, new phone):
                    //    remember resume_from if the server sent one; ensureBaseline()
                    //    turns it into a marker once the call log is readable. Without
                    //    resume_from, start from now.
                    val lastAgent = p.getString("last_agent_id", null)
                    val resumeRaw = json.optStringOrNull("resume_from")
                    val resumeFrom = parseServerTime(resumeRaw)
                    if (resumeRaw != null && resumeFrom == null)
                        Log.w(TAG, "Connect: unparseable resume_from=$resumeRaw, ignoring")
                    val plan = ConnectPlan.of(lastAgent, userId, hasLastSyncedId(context), System.currentTimeMillis())
                    // Every successful connect, whichever branch: missed WhatsApp calls
                    // notified before this moment are not recorded.
                    edit.putLong(CONNECTED_AT, plan.connectedAt)
                    when (plan.kind) {
                        ConnectPlan.Kind.AGENT_CHANGED -> {
                            clearMarker(edit)
                            // WhatsApp calls tracked for the previous agent must not upload as this one's.
                            WhatsAppStore.clearAll(context)
                            // Cube recordings made before this agent connected are never used.
                            WhatsAppRecordings.onAgentChanged(context)
                            Log.i(TAG, "Connect: agent changed, marker cleared -> baseline now")
                        }
                        ConnectPlan.Kind.SAME_AGENT -> {
                            // Marker and any active resume filter (backlog not finished)
                            // are kept; the new resume_from is not used.
                            Log.i(TAG, "Connect: same agent, keeping marker ${getLastSyncedId(context)}")
                        }
                        ConnectPlan.Kind.NO_MARKER -> {
                            clearMarker(edit)
                            if (resumeFrom != null) edit.putLong(RESUME_FROM, resumeFrom)
                            Log.i(TAG, "Connect: no marker for this agent, resume_from=$resumeRaw" +
                                if (resumeFrom != null) " (applied at baseline)" else " -> baseline now")
                        }
                    }
                    edit.putString("last_agent_id", userId)
                    // commit (not apply): must be on disk before the scheduler starts syncing.
                    edit.commit()
                    Result.success(role)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    // Registers this phone, returns its device_id from the backend.
    // Normally unused: connect() already stores the device_id the server made, and
    // both callers only register when none is stored. Kept as a fallback for
    // sessions that predate the connect flow (they have a token but no device_id).
    // Safe for a connect-issued token: /devices/register upserts the same device
    // row with new_session=False, so it never rotates the pairing session.
    suspend fun registerDevice(
        context: Context,
        brand: String,
        model: String,
        androidVersion: String,
    ): Result<String> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))
            val payload = JSONObject().apply {
                put("brand", brand)
                put("model", model)
                put("android_version", androidVersion)
            }
            val request = Request.Builder()
                .url("$BASE_URL/devices/register")
                .addHeader("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(JSON))
                .build()

            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (isUnauthorized(response.code)) {
                    onUnauthorized(context, response.code)
                    return@withContext Result.failure(UnauthorizedException())
                }
                if (!response.isSuccessful)
                    return@withContext Result.failure(Exception("Register failed (${response.code})"))
                val deviceId = JSONObject(text).getString("device_id")
                prefs(context).edit().putString("device_id", deviceId).apply()
                Result.success(deviceId)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Sends a list of calls to the backend. Returns how many were received.
    // Sends calls, returns the list of client_call_ids that still need a recording.
    suspend fun syncCalls(
        context: Context,
        deviceId: String,
        userId: String,
        calls: List<CallEntry>,
    ): Result<List<String>> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))

            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            iso.timeZone = TimeZone.getTimeZone("UTC")

            val callsArray = JSONArray()
            for (c in calls) {
                callsArray.put(JSONObject().apply {
                    put("client_call_id", c.id.toString())
                    put("phone_number", c.number)
                    put("contact_name", c.name)
                    put("direction", c.type.lowercase())
                    put("started_at", iso.format(java.util.Date(c.startedAt)))
                    put("duration_sec", c.durationSec)
                })
            }

            val payload = JSONObject().apply {
                put("device_id", deviceId)
                put("user_id", userId)
                put("calls", callsArray)
            }

            val request = Request.Builder()
                .url("$BASE_URL/calls/batch")
                .addHeader("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(JSON))
                .build()

            client.newCall(request).execute().use { response ->
                val text = response.body?.string().orEmpty()
                if (isUnauthorized(response.code)) {
                    onUnauthorized(context, response.code)
                    return@withContext Result.failure(UnauthorizedException())
                }
                if (!response.isSuccessful)
                    return@withContext Result.failure(Exception("Sync failed (${response.code})"))
                val json = JSONObject(text)
                val arr = json.getJSONArray("need_recording")
                val ids = (0 until arr.length()).map { arr.getString(it) }
                Result.success(ids)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Sends finished WhatsApp calls (channel "whatsapp"). The server builds
    // client_call_id = "wa:" + client_key and dedupes on it, so a re-send is safe.
    // Phone number only when one was found. Returns need_recording_keys (client_keys
    // whose recording the server still wants), or null when the response has none.
    suspend fun syncWhatsAppCalls(
        context: Context,
        deviceId: String,
        userId: String,
        calls: List<WhatsAppStore.QueuedCall>,
    ): Result<Set<String>?> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))

            val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US)
            iso.timeZone = TimeZone.getTimeZone("UTC")

            val callsArray = JSONArray()
            for (c in calls) {
                callsArray.put(JSONObject().apply {
                    put("channel", "whatsapp")
                    put("source", c.source)
                    put("client_key", c.clientKey)
                    put("contact_name", c.contact)
                    c.phone?.let { put("phone_number", it) }
                    put("direction", c.direction)
                    put("started_at", iso.format(java.util.Date(c.startedAt)))
                    put("duration_sec", c.durationSec)
                    // Optional; the server ignores fields it doesn't know yet.
                    put("is_group", c.isGroup)
                })
            }
            val payload = JSONObject().apply {
                put("device_id", deviceId)
                put("user_id", userId)
                put("calls", callsArray)
            }
            val request = Request.Builder()
                .url("$BASE_URL/calls/batch")
                .addHeader("Authorization", "Bearer $token")
                .post(payload.toString().toRequestBody(JSON))
                .build()

            client.newCall(request).execute().use { response ->
                if (isUnauthorized(response.code)) {
                    onUnauthorized(context, response.code)
                    return@withContext Result.failure(UnauthorizedException())
                }
                val text = response.body?.string().orEmpty()
                if (!response.isSuccessful)
                    return@withContext Result.failure(Exception("WhatsApp sync failed (${response.code})"))
                val keys = try {
                    JSONObject(text).optJSONArray("need_recording_keys")
                        ?.let { arr -> (0 until arr.length()).map { arr.getString(it) }.toSet() }
                } catch (e: Exception) {
                    null
                }
                Result.success(keys)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // Tells the backend this phone is alive, with the current recording_sources
    // (full object every time: the server replaces its stored copy) and device_status.
    // Never throws — callers just log a failure and carry on.
    suspend fun heartbeat(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))
            val body = JSONObject()
                .put("recording_sources", RecordingSources.json(context))
                // Without it WhatsApp calls with saved contacts have no number.
                .put("contacts_permission", com.example.calltrackerpoc.whatsapp.WhatsAppTracking.hasContactsPermission(context))
                // App/OS/device info and every permission/setting, for the dashboard.
                .put("device_status", DeviceStatus.json(context))
            val request = Request.Builder()
                .url("$BASE_URL/sync/heartbeat")
                .addHeader("Authorization", "Bearer $token")
                .post(body.toString().toRequestBody(JSON))
                .build()

            client.newCall(request).execute().use { response ->
                if (isUnauthorized(response.code)) {
                    onUnauthorized(context, response.code)
                    return@withContext Result.failure(UnauthorizedException())
                }
                if (!response.isSuccessful)
                    return@withContext Result.failure(Exception("Heartbeat failed (${response.code})"))
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    fun getDeviceId(context: Context): String? =
        prefs(context).getString("device_id", null)

    /** A call the server still wants audio for, rebuilt from the server's copy. */
    data class PendingRecording(val clientCallId: String, val call: CallEntry)

    // Lists this agent's recent calls (last 7 days) that still have no recording.
    // Read-only. Entries with no start time can't be matched, so they are skipped.
    suspend fun pendingRecordings(context: Context): Result<List<PendingRecording>> =
        withContext(Dispatchers.IO) {
            try {
                val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))
                val request = Request.Builder()
                    .url("$BASE_URL/recordings/pending")
                    .addHeader("Authorization", "Bearer $token")
                    .get()
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (isUnauthorized(response.code)) {
                        onUnauthorized(context, response.code)
                        return@withContext Result.failure(UnauthorizedException())
                    }
                    if (!response.isSuccessful)
                        return@withContext Result.failure(Exception("Pending recordings failed (${response.code})"))

                    val arr = JSONArray(text)
                    val list = (0 until arr.length()).mapNotNull { i ->
                        val o = arr.getJSONObject(i)
                        val cid = o.getString("client_call_id")
                        // WhatsApp calls are listed too, but dialer files must never be
                        // matched to them (the server doesn't exclude them).
                        if (cid.startsWith("wa:") || o.optStringOrNull("channel") == "whatsapp")
                            return@mapNotNull null
                        val startedAt = parseServerTime(o.optStringOrNull("started_at"))
                            ?: return@mapNotNull null
                        PendingRecording(
                            clientCallId = cid,
                            call = CallEntry(
                                id = cid.toLongOrNull() ?: 0L,
                                number = o.optStringOrNull("phone_number").orEmpty(),
                                name = o.optStringOrNull("contact_name")?.takeIf { it.isNotBlank() },
                                type = "Other",  // not used for matching
                                startedAt = startedAt,
                                durationSec = o.optLong("duration_sec", 0L),
                                simId = null,
                            ),
                        )
                    }
                    Result.success(list)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    // JSON null comes back from optString as the text "null", so check explicitly.
    private fun JSONObject.optStringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key)

    // Server times are ISO-8601, e.g. "2026-10-23T10:15:00Z" or "...+05:30".
    // A time without an offset is treated as UTC. Returns epoch millis, or null.
    private fun parseServerTime(s: String?): Long? {
        if (s.isNullOrBlank()) return null
        return try {
            java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli()
        } catch (e: java.time.format.DateTimeParseException) {
            try {
                java.time.LocalDateTime.parse(s).toInstant(java.time.ZoneOffset.UTC).toEpochMilli()
            } catch (e2: java.time.format.DateTimeParseException) {
                null
            }
        }
    }

    // Content type from the file extension; audio/mp4 when unknown.
    private fun audioMimeType(file: File): String = when (file.extension.lowercase()) {
        "m4a", "aac" -> "audio/mp4"
        "mp3" -> "audio/mpeg"
        "wav" -> "audio/wav"
        "amr" -> "audio/amr"
        "3gp" -> "audio/3gpp"
        "ogg", "opus" -> "audio/ogg"
        else -> "audio/mp4"
    }

    /** The server refused an upload (4xx other than 401/403): retrying won't help. */
    class UploadRejectedException(val code: Int) : Exception("Upload rejected ($code)")

    // Uploads one recording file for a given call.
    suspend fun uploadRecording(
        context: Context,
        deviceId: String,
        clientCallId: String,
        file: File,
    ): Result<Unit> = upload(context, deviceId, "client_call_id", clientCallId, file)
        .recoverCatching { e -> throw if (e is UploadRejectedException) Exception("Upload failed (${e.code})") else e }

    // Uploads a Cube recording for a WhatsApp call, by the call's client_key. The
    // server attaches it even when the call was synced earlier. A 4xx (except
    // 401/403) fails with UploadRejectedException.
    suspend fun uploadWhatsAppRecording(
        context: Context,
        deviceId: String,
        clientKey: String,
        file: File,
    ): Result<Unit> = upload(context, deviceId, "client_key", clientKey, file)

    private suspend fun upload(
        context: Context,
        deviceId: String,
        idField: String,
        id: String,
        file: File,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))

            val mediaType = audioMimeType(file).toMediaType()
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("device_id", deviceId)
                .addFormDataPart(idField, id)
                .addFormDataPart(
                    "file",
                    file.name,
                    file.asRequestBody(mediaType)
                )
                .build()

            val request = Request.Builder()
                .url("$BASE_URL/recordings/upload")
                .addHeader("Authorization", "Bearer $token")
                .post(body)
                .build()

            client.newCall(request).execute().use { response ->
                if (isUnauthorized(response.code)) {
                    onUnauthorized(context, response.code)
                    return@withContext Result.failure(UnauthorizedException())
                }
                if (response.code in 400..499)
                    return@withContext Result.failure(UploadRejectedException(response.code))
                if (!response.isSuccessful)
                    return@withContext Result.failure(Exception("Upload failed (${response.code})"))
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // last_synced_id is the sync marker: every call with _ID > it gets uploaded.
    // MARKER_SET marks a deliberate marker of 0 (resume_from older than every call
    // on this phone: upload the whole log). RESUME_FROM is the resume time (epoch
    // millis) from connect. Before a marker exists it is pending, waiting for
    // ensureBaseline() to turn it into a marker. After that it is a date filter:
    // syncPending() skips calls dated <= it (e.g. from a call log restored onto a
    // new phone, whose _IDs can sit above the marker), and clears it once the
    // backlog is fully synced.
    private const val MARKER_SET = "last_synced_id_set"
    private const val RESUME_FROM = "resume_from_ms"
    private const val CONNECTED_AT = "connected_at_ms"

    /** When this phone last connected successfully (epoch millis), or null if it never has. */
    fun getConnectedAt(context: Context): Long? =
        prefs(context).getLong(CONNECTED_AT, 0L).takeIf { it > 0L }

    private fun clearMarker(edit: SharedPreferences.Editor) {
        edit.remove("last_synced_id").remove(MARKER_SET).remove(RESUME_FROM)
    }

    // True once a real marker exists (baseline, resume or a sync). A plain stored
    // 0 counts as "never initialised": it can only come from a baseline taken
    // while the call log was unreadable, and syncing from 0 would upload the
    // whole history. A 0 set on purpose by a resume carries MARKER_SET.
    fun hasLastSyncedId(context: Context): Boolean {
        val p = prefs(context)
        return p.getLong("last_synced_id", 0L) > 0L || p.getBoolean(MARKER_SET, false)
    }

    /** Resume time from the last connect (epoch millis), or null. See RESUME_FROM. */
    fun getResumeFrom(context: Context): Long? {
        val p = prefs(context)
        return if (p.contains(RESUME_FROM)) p.getLong(RESUME_FROM, 0L) else null
    }

    /** The resume backlog is fully synced: stop filtering by date. */
    fun clearResumeFrom(context: Context) {
        prefs(context).edit().remove(RESUME_FROM).commit()
    }

    // Synchronous write, used for the baseline / resume marker so it is on disk
    // before anything syncs (a process kill can't lose it and re-baseline later).
    // A resume keeps RESUME_FROM as the date filter for the backlog; a
    // "start from now" baseline drops it.
    fun commitLastSyncedId(context: Context, id: Long, keepResumeFrom: Boolean = false): Boolean {
        val edit = prefs(context).edit()
            .putLong("last_synced_id", id)
            .putBoolean(MARKER_SET, true)
        if (!keepResumeFrom) edit.remove(RESUME_FROM)
        return edit.commit()
    }

    fun getLastSyncedId(context: Context): Long =
        prefs(context).getLong("last_synced_id", 0L)

    fun saveLastSyncedId(context: Context, id: Long) {
        prefs(context).edit().putLong("last_synced_id", id).apply()
    }

    // --- recording folder chosen by hand (device-level) ---
    // Absolute path on primary storage, picked on the Setup screen when
    // auto-detection misses this phone's folder. Describes the phone, not the
    // login, so a disconnect leaves it alone and a different agent inherits it.
    private const val CUSTOM_FOLDER = "custom_recording_folder"

    fun getCustomRecordingFolder(context: Context): String? =
        prefs(context).getString(CUSTOM_FOLDER, null)?.takeIf { it.isNotBlank() }

    // commit, not apply: the background worker may scan before apply lands.
    fun setCustomRecordingFolder(context: Context, path: String?) {
        val edit = prefs(context).edit()
        if (path.isNullOrBlank()) edit.remove(CUSTOM_FOLDER) else edit.putString(CUSTOM_FOLDER, path)
        edit.commit()
    }
}