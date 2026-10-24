package com.example.calltrackerpoc

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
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



    // Your computer's IP on the Wi-Fi. Change this if your IP changes.
    private const val BASE_URL = "https://call-tracker-backend-cioe.onrender.com"

    // The Render free-tier backend sleeps when idle and takes ~30–60s to wake.
    // OkHttp's 10s defaults would fail the first request after a cold start.
    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()

    // --- simple token storage on the phone ---
    private fun prefs(context: Context) =
        context.getSharedPreferences("call_tracker", Context.MODE_PRIVATE)

    fun saveToken(context: Context, token: String) {
        prefs(context).edit().putString("token", token).apply()
    }

    fun getToken(context: Context): String? =
        prefs(context).getString("token", null)

    fun saveUserId(context: Context, userId: String) {
        prefs(context).edit().putString("user_id", userId).apply()
    }

    fun getUserId(context: Context): String? =
        prefs(context).getString("user_id", null)

    // Wipes everything except the last_synced_id watermark, so a later login
    // resumes where sync left off instead of re-baselining and skipping calls.
    fun clear(context: Context) {
        val p = prefs(context)
        val marker = p.getLong("last_synced_id", 0L)
        p.edit().apply {
            clear()
            if (marker > 0L) putLong("last_synced_id", marker)
        }.apply()
    }

    // --- session expiry (server answered 401 on an authenticated request) ---
    class UnauthorizedException : Exception("Session expired")

    // Bumped whenever the session is invalidated, so the UI can switch to login.
    private val _sessionExpired = MutableStateFlow(0)
    val sessionExpired: StateFlow<Int> = _sessionExpired

    // Drops only the login (token/user/role). Keeps device_id and the
    // last_synced_id watermark so the same agent resumes where they left off.
    private fun onUnauthorized(context: Context) {
        prefs(context).edit()
            .remove("token")
            .remove("user_id")
            .remove("role")
            .putBoolean("session_expired", true)
            .apply()
        _sessionExpired.value++
    }

    fun isSessionExpired(context: Context): Boolean =
        prefs(context).getBoolean("session_expired", false)

    // --- login: sends email + password, gets back a token ---
    suspend fun login(context: Context, email: String, password: String): Result<String> =
        withContext(Dispatchers.IO) {
            try {
                val body = FormBody.Builder()
                    .add("username", email)
                    .add("password", password)
                    .build()

                val request = Request.Builder()
                    .url("$BASE_URL/auth/login")
                    .post(body)
                    .build()

                client.newCall(request).execute().use { response ->
                    val text = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        return@withContext Result.failure(
                            Exception("Login failed (${response.code})")
                        )
                    }
                    val json = JSONObject(text)
                    val token = json.getString("access_token")
                    val user = json.getJSONObject("user")
                    val role = user.getString("role")

                    // Only agents may use the app — don't save anything for admins.
                    if (role != "agent") {
                        return@withContext Result.success(role)  // return role, save nothing
                    }

                    saveToken(context, token)
                    saveUserId(context, user.getString("id"))
                    prefs(context).edit().putString("role", role).remove("session_expired").apply()
                    Result.success(role)
                }
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    private val JSON = "application/json; charset=utf-8".toMediaType()

    // Registers this phone, returns its device_id from the backend.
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
                    onUnauthorized(context)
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
                    onUnauthorized(context)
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
                        onUnauthorized(context)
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

    // Uploads one recording file for a given call.
    suspend fun uploadRecording(
        context: Context,
        deviceId: String,
        clientCallId: String,
        file: File,
    ): Result<Unit> = withContext(Dispatchers.IO) {
        try {
            val token = getToken(context) ?: return@withContext Result.failure(Exception("Not logged in"))

            val mediaType = "audio/mp4".toMediaType()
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
                    onUnauthorized(context)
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
}