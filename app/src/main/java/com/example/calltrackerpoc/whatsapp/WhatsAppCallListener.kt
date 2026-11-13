package com.example.calltrackerpoc.whatsapp

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log
import java.util.concurrent.TimeUnit

/**
 * Turns WhatsApp's call notifications into call records (WhatsApp calls are VoIP
 * and never reach the CallLog). Only com.whatsapp / com.whatsapp.w4b are looked
 * at, and only notifications that look like calls on category / channel / action
 * titles / flags are read further — message notifications are dropped untouched.
 */
class WhatsAppCallListener : NotificationListenerService() {

    companion object {
        private const val TAG = "WhatsAppCallListener"

        /** True while the system has us bound. Read by [WhatsAppTracking.ensureListenerBound]. */
        @Volatile var connected = false
            private set
    }

    override fun onListenerConnected() {
        connected = true
        Log.i(TAG, "Listener connected")
        val live = try {
            activeNotifications.orEmpty().filter { WhatsAppCallRules.isWhatsApp(it.packageName) }
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't read active notifications: $e")
            return
        }
        val liveKeys = live.map { it.key }.toSet()
        val candidates = live.mapNotNull(::readCallNotification)
        val app = applicationContext
        WhatsAppTracking.executor.execute {
            safely {
                if (!WhatsAppTracking.isActive(app)) return@safely
                val now = System.currentTimeMillis()
                val tracker = WhatsAppTracking.tracker(app)
                // Calls whose notifications went away while we weren't listening end now.
                WhatsAppTracking.deliver(app, tracker.reconcile(liveKeys, now))
                // Calls still showing are picked up (or continued after a restart).
                for (n in candidates) WhatsAppTracking.deliver(app, tracker.onPosted(n, now))
                scheduleTick()
            }
        }
    }

    override fun onListenerDisconnected() {
        connected = false
        Log.w(TAG, "Listener disconnected; requesting rebind")
        try {
            requestRebind(WhatsAppTracking.listenerComponent(this))
        } catch (e: Exception) {
            Log.w(TAG, "requestRebind failed: $e")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        if (!WhatsAppCallRules.isWhatsApp(sbn.packageName)) return
        val n = readCallNotification(sbn) ?: return  // not a call: never read further
        val now = System.currentTimeMillis()
        val app = applicationContext
        WhatsAppTracking.executor.execute {
            safely {
                if (!WhatsAppTracking.isEnabled(app)) return@safely
                WhatsAppDebugLog.add(app, "posted", n, WhatsAppCallRules.classify(n), now)
                if (!WhatsAppTracking.isActive(app)) return@safely
                WhatsAppTracking.deliver(app, WhatsAppTracking.tracker(app).onPosted(n, now))
                scheduleTick()
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        if (!WhatsAppCallRules.isWhatsApp(sbn.packageName)) return
        // The tracker only knows keys of call notifications, so passing any key is safe;
        // the content is read for the debug log only when it is a call notification.
        val n = readCallNotification(sbn)
        val key = sbn.key
        val now = System.currentTimeMillis()
        val app = applicationContext
        WhatsAppTracking.executor.execute {
            safely {
                if (!WhatsAppTracking.isEnabled(app)) return@safely
                if (n != null) WhatsAppDebugLog.add(app, "removed", n, WhatsAppCallRules.classify(n), now)
                if (!WhatsAppTracking.isActive(app)) return@safely
                WhatsAppTracking.deliver(app, WhatsAppTracking.tracker(app).onRemoved(key, now))
                scheduleTick()
            }
        }
    }

    /** Wakes the tracker when an incoming call's grace period ends (missed vs answered). */
    private fun scheduleTick() {
        val app = applicationContext
        val deadline = WhatsAppTracking.tracker(app).nextDeadline() ?: return
        val delay = (deadline - System.currentTimeMillis()).coerceAtLeast(0) + 200
        WhatsAppTracking.executor.schedule({
            safely {
                if (!WhatsAppTracking.isActive(app)) return@safely
                WhatsAppTracking.deliver(app, WhatsAppTracking.tracker(app).onTick(System.currentTimeMillis()))
                scheduleTick()
            }
        }, delay, TimeUnit.MILLISECONDS)
    }

    /**
     * Snapshot of a call notification, or null if it isn't one. Title and text are
     * read only after the call check passed on the other fields.
     */
    private fun readCallNotification(sbn: StatusBarNotification): WaNotification? {
        val notification = sbn.notification ?: return null
        val extras = notification.extras
        val meta = WaNotification(
            key = sbn.key,
            packageName = sbn.packageName,
            category = notification.category,
            channelId = notification.channelId,
            actions = notification.actions.orEmpty().mapNotNull { it?.title?.toString() },
            chronometer = extras?.getBoolean(Notification.EXTRA_SHOW_CHRONOMETER, false) == true,
            ongoingFlag = notification.flags and Notification.FLAG_ONGOING_EVENT != 0,
            isGroupSummary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0,
            whenMillis = notification.`when`,
        )
        if (!WhatsAppCallRules.isCallCandidate(meta)) return null
        return meta.copy(
            title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString(),
        )
    }

    private inline fun safely(block: () -> Unit) {
        try {
            block()
        } catch (e: Exception) {
            Log.e(TAG, "WhatsApp call tracking error", e)
        }
    }
}
