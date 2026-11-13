package com.example.calltrackerpoc.whatsapp

/** Fake WhatsApp notifications shaped like the real ones (English). */
object WaFixtures {
    const val WA = "com.whatsapp"
    const val WA_BUSINESS = "com.whatsapp.w4b"
    const val T0 = 1_700_000_000_000L

    fun ringing(key: String = "call", title: String = "Alice", pkg: String = WA) = WaNotification(
        key = key, packageName = pkg, category = "call", channelId = "voip_notification_12",
        actions = listOf("Decline", "Answer"), chronometer = false, ongoingFlag = true,
        isGroupSummary = false, whenMillis = 0, title = title, text = "Incoming voice call",
    )

    fun outgoing(key: String = "call", title: String = "Alice", text: String = "Calling…") = WaNotification(
        key = key, packageName = WA, category = "call", channelId = "voip_notification_12",
        actions = listOf("Hang up"), chronometer = false, ongoingFlag = true,
        isGroupSummary = false, whenMillis = 0, title = title, text = text,
    )

    fun ongoing(key: String = "call", title: String = "Alice", whenMillis: Long) = WaNotification(
        key = key, packageName = WA, category = "call", channelId = "voip_notification_12",
        actions = listOf("Hang up"), chronometer = true, ongoingFlag = true,
        isGroupSummary = false, whenMillis = whenMillis, title = title, text = "Ongoing voice call",
    )

    fun missed(
        key: String = "missed",
        title: String = "Alice",
        whenMillis: Long,
        text: String = "Missed voice call",
        summary: Boolean = false,
    ) = WaNotification(
        key = key, packageName = WA, category = "missed_call", channelId = "missed_calls",
        actions = listOf("Call back", "Message"), chronometer = false, ongoingFlag = false,
        isGroupSummary = summary, whenMillis = whenMillis, title = title, text = text,
    )

    fun message(key: String = "msg", title: String = "Bob", text: String = "see you at 5") = WaNotification(
        key = key, packageName = WA, category = "msg", channelId = "individual_chat_defaults_3",
        actions = listOf("Reply", "Mark as read"), chronometer = false, ongoingFlag = false,
        isGroupSummary = false, whenMillis = T0, title = title, text = text,
    )

    class MemoryStore : TrackerStore {
        var state = TrackerState()
        override fun load() = state
        override fun save(state: TrackerState) { this.state = state }
    }
}
