package com.example.calltrackerpoc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class CubeFileParserTest {

    private val ist = ZoneId.of("Asia/Kolkata")
    private fun at(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int) =
        LocalDateTime.of(y, mo, d, h, mi, s).atZone(ist).toInstant().toEpochMilli()

    private fun parse(name: String) = CubeFileParser.parse(name, ist)

    @Test fun realWhatsAppFile() {
        val f = parse("whatsapp_20261110-164539_ashin Brdgn.amr")!!
        assertEquals(CubeApp.WHATSAPP, f.app)
        assertEquals("ashin Brdgn", f.contactName)
        assertNull(f.phoneRaw)
        assertEquals(at(2026, 11, 10, 16, 45, 39), f.startedAt)
    }

    @Test fun realPhoneFile() {
        val f = parse("phone_20261110-153453__918943379345.amr")!!
        assertEquals(CubeApp.PHONE, f.app)
        assertNull(f.contactName)
        assertEquals("918943379345", f.phoneRaw)
        assertEquals(at(2026, 11, 10, 15, 34, 53), f.startedAt)
    }

    @Test fun whatsAppNumberOnlyName_isTheNumber() {
        val f = parse("whatsapp_20261110-164539_+91 89433 79345.amr")!!
        assertEquals(CubeApp.WHATSAPP, f.app)
        assertNull(f.contactName)
        assertEquals("+91 89433 79345", f.phoneRaw)
    }

    @Test fun nameWithUnderscore_keepsWholeRemainder() {
        val f = parse("whatsapp_20261110-164539_ashin_Brdgn office.amr")!!
        assertEquals("ashin_Brdgn office", f.contactName)
    }

    @Test fun upperCasePrefix() {
        val f = parse("WHATSAPP_20261110-164539_Ashin.AMR")!!
        assertEquals(CubeApp.WHATSAPP, f.app)
        assertEquals("Ashin", f.contactName)
    }

    @Test fun businessAndUnknownPrefixes() {
        assertEquals(CubeApp.WHATSAPP_BUSINESS, parse("whatsapp_business_20261110-164539_Ashin.amr")!!.app)
        val other = parse("telegram_20261110-164539_Ashin.amr")!!
        assertEquals(CubeApp.OTHER, other.app)
        assertEquals("telegram", other.prefix)
    }

    @Test fun garbage_isNull() {
        assertNull(parse("Call recording Ashin_261110_164539.m4a"))
        assertNull(parse("whatsapp_2026111-164539_Ashin.amr"))
        assertNull(parse("whatsapp_20261340-164539_Ashin.amr"))  // month 13
        assertNull(parse("whatsapp_20261131-164539_Ashin.amr"))  // 31 November
        assertNull(parse("_20261110-164539_Ashin.amr"))
        assertNull(parse("random.mp3"))
        assertNull(parse(""))
    }
}
