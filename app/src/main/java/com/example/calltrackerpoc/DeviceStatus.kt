package com.example.calltrackerpoc

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.calltrackerpoc.whatsapp.WhatsAppTracking
import org.json.JSONObject

/**
 * The `device_status` object sent with every heartbeat: app/OS/device info plus
 * the state of every permission and setting the app relies on, so the dashboard
 * can show why a phone isn't syncing.
 *
 * [build] is pure (no Android calls) so the payload can be unit tested; [collect]
 * reads the real values from the phone.
 */
object DeviceStatus {

    /** Cube ACR's package; also listed under <queries> in the manifest (package visibility). */
    const val CUBE_ACR_PACKAGE = "com.catalinagroup.callrecorder"

    data class Info(
        val appVersion: String,
        val appBuild: Int,
        val androidVersion: String,
        val sdkInt: Int,
        val manufacturer: String,
        val model: String,
    )

    /** Only what the app actually uses; nothing here would always read as missing. */
    data class Checks(
        val callLog: Boolean,
        val contacts: Boolean,
        /** MANAGE_EXTERNAL_STORAGE on 11+, READ_EXTERNAL_STORAGE below (what recording scans use). */
        val allFilesAccess: Boolean,
        val batteryUnrestricted: Boolean,
        /** Our WhatsApp notification listener is enabled. */
        val notificationListener: Boolean,
        val cubeInstalled: Boolean,
    )

    fun build(info: Info, checks: Checks): Map<String, Any> = linkedMapOf(
        "app_version" to info.appVersion,
        "app_build" to info.appBuild,
        "android_version" to info.androidVersion,
        "sdk_int" to info.sdkInt,
        "manufacturer" to info.manufacturer,
        "model" to info.model,
        "permissions" to linkedMapOf(
            "call_log" to checks.callLog,
            "contacts" to checks.contacts,
            "all_files_access" to checks.allFilesAccess,
            "battery_unrestricted" to checks.batteryUnrestricted,
            "notification_listener" to checks.notificationListener,
            "cube_installed" to checks.cubeInstalled,
        ),
    )

    fun json(context: Context): JSONObject = toJson(collect(context))

    fun collect(context: Context): Map<String, Any> = build(
        Info(
            appVersion = BuildConfig.VERSION_NAME,
            appBuild = BuildConfig.VERSION_CODE,
            androidVersion = Build.VERSION.RELEASE.orEmpty(),
            sdkInt = Build.VERSION.SDK_INT,
            manufacturer = Build.MANUFACTURER.orEmpty(),
            model = Build.MODEL.orEmpty(),
        ),
        Checks(
            callLog = granted(context, Manifest.permission.READ_CALL_LOG),
            contacts = granted(context, Manifest.permission.READ_CONTACTS),
            allFilesAccess = safe { hasAllFilesAccess(context) },
            batteryUnrestricted = safe { isIgnoringBatteryOptimizations(context) },
            notificationListener = safe { WhatsAppTracking.hasNotificationAccess(context) },
            cubeInstalled = isInstalled(context, CUBE_ACR_PACKAGE),
        ),
    )

    @Suppress("UNCHECKED_CAST")
    private fun toJson(map: Map<String, Any>): JSONObject = JSONObject().apply {
        for ((k, v) in map) put(k, if (v is Map<*, *>) toJson(v as Map<String, Any>) else v)
    }

    private fun granted(context: Context, permission: String): Boolean = safe {
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private fun isInstalled(context: Context, pkg: String): Boolean =
        try {
            context.packageManager.getPackageInfo(pkg, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        } catch (e: Exception) {
            Log.w("DeviceStatus", "Package check failed: $e")
            false
        }

    private inline fun safe(block: () -> Boolean): Boolean =
        try {
            block()
        } catch (e: Exception) {
            Log.w("DeviceStatus", "Check failed: $e")
            false
        }
}
