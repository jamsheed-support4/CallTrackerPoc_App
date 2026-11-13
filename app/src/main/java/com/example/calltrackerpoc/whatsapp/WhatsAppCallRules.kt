package com.example.calltrackerpoc.whatsapp

/**
 * A WhatsApp notification reduced to the fields the call rules need. Plain Kotlin
 * (no Android types), so the rules and the state machine run in JVM unit tests.
 *
 * [title] and [text] are only filled in AFTER [WhatsAppCallRules.isCallCandidate]
 * said yes on the other fields, so message notifications are never read.
 */
data class WaNotification(
    val key: String,
    val packageName: String,
    val category: String?,
    val channelId: String?,
    val actions: List<String>,
    /** EXTRA_SHOW_CHRONOMETER (what Notification.Builder.setUsesChronometer sets). */
    val chronometer: Boolean,
    /** FLAG_ONGOING_EVENT. */
    val ongoingFlag: Boolean,
    /** FLAG_GROUP_SUMMARY. */
    val isGroupSummary: Boolean,
    /** Notification.when (epoch millis, 0 if unset). With a chronometer, the connect time. */
    val whenMillis: Long,
    val title: String? = null,
    val text: String? = null,
)

/** What a WhatsApp call notification means. */
enum class WaCallKind { RINGING, OUTGOING, ONGOING, MISSED, OTHER_CALL }

/**
 * Text and action-title patterns, lowercase. English only for now; another
 * language is a new instance of this class (see [WhatsAppCallRules.patterns]).
 * Category, channel and chronometer are the primary signals; these are secondary.
 */
data class WaCallPatterns(
    /** Substrings of notification channel ids used for calls (message channels don't contain them). */
    val callChannelHints: List<String>,
    val answerActions: List<String>,
    val declineActions: List<String>,
    val hangUpActions: List<String>,
    val callBackActions: List<String>,
    val incomingText: List<String>,
    val outgoingText: List<String>,
    val ongoingText: List<String>,
    val missedText: List<String>,
    /** Titles that are the app name rather than a contact (summaries). */
    val appTitles: List<String>,
) {
    companion object {
        val ENGLISH = WaCallPatterns(
            callChannelHints = listOf("call", "voip"),
            answerActions = listOf("answer", "accept"),
            declineActions = listOf("decline", "reject"),
            hangUpActions = listOf("hang up", "end call", "end"),
            callBackActions = listOf("call back"),
            incomingText = listOf("incoming voice call", "incoming video call", "incoming call"),
            outgoingText = listOf("calling", "ringing"),
            ongoingText = listOf("ongoing voice call", "ongoing video call", "ongoing call"),
            missedText = listOf("missed voice call", "missed video call", "missed call"),
            appTitles = listOf("whatsapp", "whatsapp business"),
        )
    }
}

/** Every rule for recognising WhatsApp call notifications lives here. */
object WhatsAppCallRules {

    val PACKAGES = setOf("com.whatsapp", "com.whatsapp.w4b")

    // Values of Notification.CATEGORY_* (literals so the rules stay plain JVM code).
    const val CATEGORY_CALL = "call"
    const val CATEGORY_MISSED_CALL = "missed_call"
    const val CATEGORY_MESSAGE = "msg"

    @Volatile var patterns: WaCallPatterns = WaCallPatterns.ENGLISH

    fun isWhatsApp(packageName: String?): Boolean = packageName in PACKAGES

    /**
     * True if this looks like a call notification, judged ONLY on category,
     * channel, action titles and flags — never on title or text. Anything that
     * fails this (every message notification) is dropped without being read.
     */
    fun isCallCandidate(n: WaNotification): Boolean {
        if (!isWhatsApp(n.packageName)) return false
        if (n.category == CATEGORY_MESSAGE) return false
        if (n.category == CATEGORY_CALL || n.category == CATEGORY_MISSED_CALL) return true
        val p = patterns
        val channel = n.channelId?.lowercase()
        if (channel != null && p.callChannelHints.any { it in channel }) return true
        val callActions = p.answerActions + p.declineActions + p.hangUpActions + p.callBackActions
        if (n.actions.any { matchesAction(it, callActions) }) return true
        return n.chronometer && n.ongoingFlag
    }

    /** What the notification means, or null if it isn't a WhatsApp call notification. */
    fun classify(n: WaNotification): WaCallKind? {
        if (!isCallCandidate(n)) return null
        val p = patterns
        val text = n.text.orEmpty().lowercase()
        val hasAnswer = n.actions.any { matchesAction(it, p.answerActions) }
        val hasHangUp = n.actions.any { matchesAction(it, p.hangUpActions) }

        if (n.category == CATEGORY_MISSED_CALL) return WaCallKind.MISSED
        if (!hasAnswer && !hasHangUp && !n.chronometer && p.missedText.any { it in text }) return WaCallKind.MISSED
        if (hasAnswer || (!n.chronometer && p.incomingText.any { it in text })) return WaCallKind.RINGING
        if (n.chronometer || p.ongoingText.any { it in text }) return WaCallKind.ONGOING
        // A call notification while not ringing: hang-up only, "Calling…", "Ringing…".
        if (hasHangUp || p.outgoingText.any { it in text } || n.category == CATEGORY_CALL) return WaCallKind.OUTGOING
        return WaCallKind.OTHER_CALL
    }

    /** Contact (or group) name from the title; null when the title is empty or the app name. */
    fun contactName(n: WaNotification): String? {
        val cleaned = n.title.orEmpty().trim()
            .replace(Regex("""\s*\(\d+\)$"""), "")  // "Alice (3)"
            .trim()
        if (cleaned.isEmpty()) return null
        if (patterns.appTitles.any { cleaned.equals(it, ignoreCase = true) }) return null
        return cleaned
    }

    /** A title that is a phone number (unsaved contact), e.g. "+91 98765 43210". */
    fun looksLikePhoneNumber(s: String): Boolean =
        Regex("""^\+?[\d\s\-().]+$""").matches(s.trim()) && s.count(Char::isDigit) >= 7

    private fun matchesAction(title: String, patterns: List<String>): Boolean {
        val t = title.trim().lowercase()
        return patterns.any { t == it || t.startsWith("$it ") }
    }
}
