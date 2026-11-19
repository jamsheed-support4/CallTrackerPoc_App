package com.example.calltrackerpoc.whatsapp

/**
 * Comparing contact names from different sources (WhatsApp notification title,
 * Cube ACR file name, phone contacts). Pure Kotlin, unit-tested.
 *
 * Cube can't put `/ \ : * ? " < > |` in a file name and replaces them (with `_`),
 * so "861/2005/Sreepa S" in WhatsApp is "861_2005_Sreepa S" in Cube's file.
 * Names are only compared through [key]; the original is kept for display and storage.
 */
object ContactNames {

    /**
     * Lower-case; every character that isn't a letter or digit (punctuation, `_`,
     * spaces, emoji, …) is a separator; runs of separators become one space; trimmed.
     * Combining marks (Malayalam/Hindi vowel signs) belong to the letter before them.
     */
    fun key(name: String): String {
        val out = StringBuilder(name.length)
        var pendingSpace = false
        for (ch in name.lowercase()) {
            if (isWordChar(ch)) {
                if (pendingSpace && out.isNotEmpty()) out.append(' ')
                pendingSpace = false
                out.append(ch)
            } else {
                pendingSpace = true
            }
        }
        return out.toString()
    }

    /** Same non-empty [key]. */
    fun same(a: String, b: String): Boolean {
        val ka = key(a)
        return ka.isNotEmpty() && ka == key(b)
    }

    private fun isWordChar(ch: Char): Boolean = ch.isLetterOrDigit() || when (Character.getType(ch).toByte()) {
        Character.NON_SPACING_MARK, Character.COMBINING_SPACING_MARK, Character.ENCLOSING_MARK -> true
        else -> false
    }
}
