package com.example.calltrackerpoc.whatsapp

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactNamesTest {

    @Test fun key_slashesAndUnderscoresAreTheSame() {
        assertEquals("861 2005 sreepa s", ContactNames.key("861/2005/Sreepa S"))
        assertEquals("861 2005 sreepa s", ContactNames.key("861_2005_Sreepa S"))
        assertTrue(ContactNames.same("861/2005/Sreepa S", "861_2005_Sreepa S"))
    }

    @Test fun key_separatorsCollapsedAndTrimmed() {
        assertEquals("a b c", ContactNames.key("  A:/?*|  B\\\"<>.-_C  "))
        assertEquals("sreepa s", ContactNames.key("Sreepa  S"))
        assertEquals("anu kollam", ContactNames.key("🌸 Anu 🌸🌸 Kollam 🌸"))
    }

    @Test fun key_keepsNonLatinLettersAndVowelSigns() {
        // Malayalam vowel signs / virama are combining marks: they stay part of the word.
        assertEquals("ശ്രീപ", ContactNames.key("ശ്രീപ"))
        assertTrue(ContactNames.same("ശ്രീപ/2005", "ശ്രീപ_2005"))
        assertFalse(ContactNames.same("ശ്രീപ", "ശരപ"))
    }

    @Test fun digitsMatter() {
        assertFalse(ContactNames.same("861/2005/Sreepa S", "862_2005_Sreepa S"))
        assertFalse(ContactNames.same("861/2005/Sreepa S", "861_2006_Sreepa S"))
        // A separator between digits is significant too.
        assertFalse(ContactNames.same("861/2005/Sreepa S", "8612005_Sreepa S"))
    }

    @Test fun emptyNeverMatches() {
        assertFalse(ContactNames.same("", ""))
        assertFalse(ContactNames.same("🌸", "_"))
        assertEquals("", ContactNames.key(" /_ "))
    }
}
