package com.example.calltrackerpoc.whatsapp

/**
 * Choosing the phone number for a WhatsApp call from saved contacts, and filling
 * it in later for queued calls that had none. Pure Kotlin, unit-tested.
 */
object PhoneNumbers {

    /** Numbers compare by their last 10 digits; shorter than this isn't a phone number. */
    private const val MIN_DIGITS = 6

    fun normalise(number: String): String? =
        number.filter(Char::isDigit).takeLast(10).takeIf { it.length >= MIN_DIGITS }

    /**
     * The number to send, from every number of every saved contact matching the
     * call's name (one contact or several). All the same number once normalised
     * → that number (the first one given, e.g. the E.164 form); different numbers
     * → null, as we can't tell which one WhatsApp used; none → null.
     */
    fun pick(numbers: List<String>): String? {
        val byKey = linkedMapOf<String, String>()
        for (n in numbers) {
            val trimmed = n.trim()
            val key = normalise(trimmed) ?: continue
            byKey.putIfAbsent(key, trimmed)
        }
        return byKey.values.singleOrNull()
    }

    /**
     * Numbers found now for queued (not yet uploaded) calls that were queued without
     * one: client_key → number. [lookup] is asked once per distinct contact name.
     * Calls that already have a number, and names still without one, are left out.
     */
    fun backfill(queued: List<WhatsAppStore.QueuedCall>, lookup: (String) -> String?): Map<String, String> {
        val missing = queued.filter { it.phone == null }
        if (missing.isEmpty()) return emptyMap()
        val found = mutableMapOf<String, String?>()
        val out = mutableMapOf<String, String>()
        for (c in missing) {
            if (c.contact !in found) found[c.contact] = lookup(c.contact)?.trim()?.takeIf { it.isNotEmpty() }
            val number = found[c.contact] ?: continue
            out[c.clientKey] = number
        }
        return out
    }
}
