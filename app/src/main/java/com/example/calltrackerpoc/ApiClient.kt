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
        // last agent, so their next login (e.g. after a 401) keeps the watermark.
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

    // Logout: drops the login only. Keeps last_synced_id and last_agent_id so the
    // same agent connecting again resumes without losing calls made while logged
    // out. Keeps device_id too. The next connect clears both if the agent changed.
    fun logout(context: Context) {
        prefs(context).edit()
            .remove("token")
            .remove("user_id")
            .remove("role")
            .remove("session_expired")
            .remove("device_disconnected")
            .commit()
    }

    /** The code belongs to an account that isn't an agent. Nothing was saved. */
    class NotAgentException(val role: String) : Exception("This app is for agents. Admins use the dashboard.")

    /** 401 from /devices/connect: unknown code, or the agent is disabled. */
    class InvalidCodeException : Exception("Invalid or inactive connect code")

    /** 429 from /devices/connect: the per-IP rate limit kicked in. */
    class TooManyAttemptsException : Exception("Too many attempts")

    // --- session expiry (server answered 401 on an authenticated request) ---
    class UnauthorizedException : Exception("Session expired")

    // Bumped whenever the session is invalidated, so the UI can switch to Connect.
    private val _sessionExpired = MutableStateFlow(0)
    val sessionExpired: StateFlow<Int> = _sessionExpired

    // The backend's distinct 401 for "this token is valid, but the account has
    // since been connected on another phone". Matched on the detail text, which
    // auth.py returns verbatim; anything else is an ordinary expired session.
    private const val DISCONNECTED_DETAIL = "no longer the active device"

    private fun isDisconnectedBody(body: String): Boolean =
        body.contains(DISCONNECTED_DETAIL, ignoreCase = true)

    // Drops only the login (token/user/role). Keeps device_id and the
    // last_synced_id watermark so the same agent resumes where they left off.
    private fun onUnauthorized(context: Context, body: String = "") {
        prefs(context).edit()
            .remove("token")
            .remove("user_id")
            .remove("role")
            .putBoolean("session_expired", true)
            .putBoolean("device_disconnected", isDisconnectedBody(body))
            .apply()
        _sessionExpired.value++
    }

    fun isSessionExpired(context: Context): Boolean =
        prefs(context).getBoolean("session_expired", false)

    /** True when the last 401 was "the account was connected on another phone". */
    fun isDeviceDisconnected(context: Context): Boolean =
        prefs(context).getBoolean("device_disconnected", false)

    private val JSON = "application/json; charset=utf-8".toMediaType()

    // --- connect: pairs this phone with an agent's connect code ---
    // Public endpoint, no email or password. The returned token is bound to the
    // device row the server creates/rotates here, so connecting the same account
    // on another phone makes this phone's token 401 ("no longer the active device").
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
                        .remove("session_expired")
                        .remove("device_disconnected")
                    // Same agent as last time: keep the watermark, so calls made while
                    // disconnected still sync. A different agent (or none remembered):
                    // drop it, so ensureBaseline() starts fresh from now and nobody
                    // gets the previous agent's calls.
                    if (p.getString("last_agent_id", null) != userId) {
                        edit.remove("last_synced_id")
                        Log.i(TAG, "Connect: agent changed, watermark cleared for a fresh start")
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
                if (response.code == 401) {
                    onUnauthorized(context, text)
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
                if (response.code == 401) {
                    onUnauthorized(context, text)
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

    // Tells the backend this phone is alive. No body; the server records the time.
    // Never throws — callers just log a failure and carry on.
    suspend fun heartbeat(context: Context): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))
            val request = Request.Builder()
                .url("$BASE_URL/sync/heartbeat")
                .addHeader("Authorization", "Bearer $token")
                .post(ByteArray(0).toRequestBody())
                .build()

            client.newCall(request).execute().use { response ->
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
                    if (response.code == 401) {
                        onUnauthorized(context, text)
                        return@withContext Result.failure(UnauthorizedException())
                    }
                    if (!response.isSuccessful)
                        return@withContext Result.failure(Exception("Pending recordings failed (${response.code})"))

                    val arr = JSONArray(text)
                    val list = (0 until arr.length()).mapNotNull { i ->
                        val o = arr.getJSONObject(i)
                        val cid = o.getString("client_call_id")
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

    // Uploads one recording file for a given call.
    suspend fun uploadRecording(
        context: Context,
        deviceId: String,
        clientCallId: String,
        file: File,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))

            val mediaType = audioMimeType(file).toMediaType()
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("device_id", deviceId)
                .addFormDataPart("client_call_id", clientCallId)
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
                if (response.code == 401) {
                    onUnauthorized(context, response.body?.string().orEmpty())
                    return@withContext Result.failure(UnauthorizedException())
                }
                if (!response.isSuccessful)
                    return@withContext Result.failure(Exception("Upload failed (${response.code})"))
                Result.success(Unit)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    // True once a real watermark exists (first-run baseline or a sync). A stored
    // 0 counts as "never initialised": it can only come from a baseline taken
    // while the call log was unreadable, and syncing from 0 would upload the
    // whole history.
    fun hasLastSyncedId(context: Context): Boolean =
        prefs(context).getLong("last_synced_id", 0L) > 0L

    // Synchronous write, used for the first-run baseline so it is on disk
    // before anything syncs (a process kill can't lose it and re-baseline later).
    fun commitLastSyncedId(context: Context, id: Long): Boolean =
        prefs(context).edit().putLong("last_synced_id", id).commit()

    fun getLastSyncedId(context: Context): Long =
        prefs(context).getLong("last_synced_id", 0L)

    fun saveLastSyncedId(context: Context, id: Long) {
        prefs(context).edit().putLong("last_synced_id", id).apply()
    }

    // --- recording folder chosen by hand (device-level) ---
    // Absolute path on primary storage, picked on the Setup screen when
    // auto-detection misses this phone's folder. Describes the phone, not the
    // login, so logout() leaves it alone and a different agent inherits it.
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