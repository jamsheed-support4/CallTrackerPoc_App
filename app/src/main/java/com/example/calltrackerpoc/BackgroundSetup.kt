package com.example.calltrackerpoc

import android.annotation.SuppressLint
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

/**
 * "Background setup" prompts so OEM battery savers don't kill background sync:
 * a battery-optimization exemption (shown only until granted) and, on brands that
 * have a separate autostart permission (Xiaomi, Oppo family, Vivo), an autostart
 * deep-link with manual steps as a fallback. Other brands only need the battery
 * exemption, so the autostart button is hidden there.
 */
@Composable
fun BackgroundSetupSection(resumeTick: Int) {
    val context = LocalContext.current
    var batteryExempt by remember { mutableStateOf(isIgnoringBatteryOptimizations(context)) }
    var autostartNote by remember { mutableStateOf<String?>(null) }

    // Re-check when returning from the system dialog / settings.
    LaunchedEffect(resumeTick) {
        batteryExempt = isIgnoringBatteryOptimizations(context)
    }

    val brand = PhoneBrand.detect()

    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Background setup", fontWeight = FontWeight.SemiBold)
            Text(
                "So calls keep syncing when the app is closed:",
                style = MaterialTheme.typography.bodySmall,
            )

            if (!batteryExempt) {
                Button(onClick = { requestIgnoreBatteryOptimizations(context) }) {
                    Text("Allow running in background")
                }
            } else {
                Text("✓ Battery optimization: off for this app", style = MaterialTheme.typography.bodySmall)
            }

            if (brand.hasAutostart) {
                OutlinedButton(onClick = {
                    autostartNote = if (openAutostartSettings(context, brand)) null
                    else "Couldn't open the autostart screen directly — follow the steps below."
                }) {
                    Text("Enable autostart")
                }

                if (autostartNote != null) {
                    Text(
                        autostartNote!!,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            brand.note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

// ---------- battery optimization ----------

fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

/** Opens the one-tap system "Allow / Deny" dialog; falls back to the full list in Settings. */
@SuppressLint("BatteryLife")
fun requestIgnoreBatteryOptimizations(context: Context) {
    val direct = Intent(
        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        Uri.parse("package:${context.packageName}"),
    )
    if (tryStart(context, direct)) return
    tryStart(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
}

// ---------- OEM autostart ----------

/**
 * [note] is the manual steps for autostart brands, or an optional one-line tip for
 * the rest. Only brands with [autostartScreens] get the "Enable autostart" button.
 */
enum class PhoneBrand(val note: String?, val autostartScreens: List<ComponentName>) {
    XIAOMI(
        "Xiaomi / Redmi / Poco: Security app → Manage apps → Permissions → Autostart → turn on Call Tracker. " +
            "Also: Settings → Apps → Call Tracker → Battery saver → No restrictions.",
        listOf(
            ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            ComponentName("com.miui.securitycenter", "com.miui.powercenter.PowerSettings"),
        ),
    ),
    OPPO(
        "Oppo / Realme / OnePlus: Settings → Apps → App management → Call Tracker → turn on Auto launch (or Allow auto-start), " +
            "then Battery usage → Allow background activity.",
        listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity"),
            ComponentName("com.oneplus.security", "com.oneplus.security.chainlaunch.view.ChainLaunchAppListActivity"),
        ),
    ),
    VIVO(
        "Vivo / iQOO: i Manager → App manager → Autostart manager → turn on Call Tracker. " +
            "Also: Settings → Battery → Background power consumption → allow Call Tracker.",
        listOf(
            ComponentName("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgStartUpManagerActivity"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.BgStartUpManager"),
            ComponentName("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity"),
        ),
    ),
    // No autostart toggle on these; the battery exemption above covers them.
    SAMSUNG(
        "Samsung: also make sure Call Tracker isn't in Battery → Background usage limits → Sleeping / Deep sleeping apps.",
        emptyList(),
    ),
    OTHER(null, emptyList());

    val hasAutostart: Boolean get() = autostartScreens.isNotEmpty()

    companion object {
        fun detect(): PhoneBrand {
            val id = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
            return when {
                listOf("xiaomi", "redmi", "poco").any { it in id } -> XIAOMI
                listOf("oppo", "realme", "oneplus").any { it in id } -> OPPO
                listOf("vivo", "iqoo").any { it in id } -> VIVO
                "samsung" in id -> SAMSUNG
                else -> OTHER
            }
        }
    }
}

/**
 * Tries each known OEM autostart/background screen for this brand (undocumented,
 * vary by OS version). Returns true if one opened. If none did, opens the app's
 * own info page as a starting point and returns false so the UI can point to the
 * manual steps.
 */
fun openAutostartSettings(context: Context, brand: PhoneBrand): Boolean {
    for (component in brand.autostartScreens) {
        if (tryStart(context, Intent().setComponent(component))) return true
    }
    tryStart(
        context,
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}")),
    )
    return false
}

/** startActivity that never throws (missing activity, not exported, OEM SecurityException…). */
private fun tryStart(context: Context, intent: Intent): Boolean = try {
    if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    context.startActivity(intent)
    true
} catch (e: Exception) {
    false
}
