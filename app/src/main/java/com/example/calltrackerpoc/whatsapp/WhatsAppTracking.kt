package com.example.calltrackerpoc.whatsapp

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.ContactsContract
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.example.calltrackerpoc.ApiClient
import com.example.calltrackerpoc.Consent
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService

/** Settings, permissions and plumbing around WhatsApp call tracking. */
object WhatsAppTracking {

    private const val TAG = "WhatsAppTracking"
    private const val PREFS = "whatsapp_tracking"
    private const val ENABLED = "enabled"

    /** One thread for all tracker work: events are applied in order, off the main thread. */
    val executor: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor()

    @Volatile private var tracker: WhatsAppCallTracker? = null

    fun tracker(context: Context): WhatsAppCallTracker =
        tracker ?: synchronized(this) {
            tracker ?: context.applicationContext.let { app ->
                WhatsAppCallTracker(WhatsAppStore.trackerStore(app)) { ApiClient.getConnectedAt(app) }
            }.also { tracker = it }
        }

    // ---------- settings ----------

    /** "Track WhatsApp calls" (device-level, default on). */
    fun isEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(ENABLED, true)

    fun setEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(ENABLED, enabled).commit()
        // Calls in progress can't finish cleanly once we stop listening.
        if (!enabled) executor.execute { WhatsAppStore.clearTrackerState(context.applicationContext); tracker = null }
    }

    /** Track only when switched on, connected, and the agent has seen the consent notice. */
    fun isActive(context: Context): Boolean =
        isEnabled(context) && ApiClient.getToken(context) != null && Consent.isAcknowledged(context)

    // ---------- notification access ----------

    fun listenerComponent(context: Context) = ComponentName(context, WhatsAppCallListener::class.java)

    fun hasNotificationAccess(context: Context): Boolean =
        context.packageName in NotificationManagerCompat.getEnabledListenerPackages(context)

    fun openNotificationAccessSettings(context: Context) {
        val intent = Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't open notification access settings: $e")
        }
    }

    /** App info page, where Android 13+ hides "Allow restricted settings" (⋮ menu). */
    fun openAppInfo(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
        if (context !is android.app.Activity) intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try {
            context.startActivity(intent)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't open app info: $e")
        }
    }

    /** Access granted but the system dropped our listener (OEM kill, update): ask it to bind again. */
    fun ensureListenerBound(context: Context) {
        if (!isEnabled(context) || !hasNotificationAccess(context) || WhatsAppCallListener.connected) return
        try {
            NotificationListenerService.requestRebind(listenerComponent(context))
            Log.i(TAG, "Notification listener not connected; requested rebind")
        } catch (e: Exception) {
            Log.w(TAG, "requestRebind failed: $e")
        }
    }

    // ---------- finished calls ----------

    /** Grace periods may have run out while nothing else happened (e.g. process was asleep). */
    fun flushExpired(context: Context) {
        if (!isActive(context)) return
        deliver(context, tracker(context).onTick(System.currentTimeMillis()))
    }

    /** Queues finished calls for upload and asks for a sync soon. */
    fun deliver(context: Context, calls: List<CompletedCall>) {
        if (calls.isEmpty()) return
        val app = context.applicationContext
        val queued = calls.map { c ->
            WhatsAppStore.QueuedCall(
                clientKey = c.clientKey,
                pkg = c.pkg,
                contact = c.contact,
                direction = c.direction,
                startedAt = c.startedAt,
                durationSec = c.durationSec,
                phone = phoneFor(app, c.contact),
                connectedAt = c.connectedAt,
            )
        }
        WhatsAppStore.enqueue(app, queued)
        Log.i(TAG, "Queued ${queued.size} WhatsApp call(s): ${queued.joinToString { "${it.direction}/${it.durationSec}s" }}")
        WhatsAppSyncWorker.enqueue(app)
    }

    // ---------- contacts ----------

    fun hasContactsPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) ==
            PackageManager.PERMISSION_GRANTED

    /** The title is the number itself (unsaved contact), or one saved contact with the same name ([ContactNames.key]) has one number. */
    fun phoneFor(context: Context, contact: String): String? {
        if (WhatsAppCallRules.looksLikePhoneNumber(contact)) return contact.trim()
        return try {
            lookupPhoneNumber(context, contact)
        } catch (e: Exception) {
            Log.w(TAG, "Contact lookup failed: $e")
            null
        }
    }

    private fun lookupPhoneNumber(context: Context, name: String): String? {
        if (!hasContactsPermission(context)) return null
        val resolver = context.contentResolver
        // Compared by ContactNames.key, not SQL equality: a Cube-only call's name has
        // "_" where the saved contact has "/" ("861_2005_Sreepa S" vs "861/2005/Sreepa S").
        val key = ContactNames.key(name)
        if (key.isEmpty()) return null
        val ids = mutableSetOf<Long>()
        resolver.query(
            ContactsContract.Contacts.CONTENT_URI,
            arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
            "${ContactsContract.Contacts.HAS_PHONE_NUMBER} = 1",
            null,
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val display = c.getString(1) ?: continue
                if (ContactNames.key(display) == key) ids += c.getLong(0)
            }
        }
        if (ids.size != 1) return null  // no match, or ambiguous

        val numbers = mutableMapOf<String, String>()  // last 10 digits -> number to send
        resolver.query(
            ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
            arrayOf(
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.NORMALIZED_NUMBER,
            ),
            "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} = ?",
            arrayOf(ids.first().toString()),
            null,
        )?.use { c ->
            while (c.moveToNext()) {
                val number = c.getString(1)?.takeIf { it.isNotBlank() } ?: c.getString(0) ?: continue
                val digits = number.filter(Char::isDigit).takeLast(10)
                if (digits.length >= 6) numbers.putIfAbsent(digits, number)
            }
        }
        // Several different numbers: we can't tell which one WhatsApp used.
        return numbers.values.singleOrNull()
    }
}
