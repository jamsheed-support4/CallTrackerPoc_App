package com.example.calltrackerpoc

import com.example.calltrackerpoc.whatsapp.WhatsAppCallRules
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle

/** Which app a Cube ACR recording belongs to, from its file-name prefix. */
enum class CubeApp { PHONE, WHATSAPP, WHATSAPP_BUSINESS, OTHER }

/**
 * A Cube ACR recording, from its file name only.
 * [startedAt] is Cube's timestamp (device local time), roughly when the call connected.
 */
data class CubeFile(
    val app: CubeApp,
    /** The prefix as written in the file name, e.g. "whatsapp". */
    val prefix: String,
    val contactName: String?,
    val phoneRaw: String?,
    val startedAt: Long,
)

/**
 * Parses Cube ACR file names (pure Kotlin, no Android):
 *  - `whatsapp_20261110-164539_ashin Brdgn.amr`  (WhatsApp: contact name, may contain spaces/underscores)
 *  - `phone_20261110-153453__918943379345.amr`   (phone call: number)
 * Anything else returns null.
 */
object CubeFileParser {

    /**
     * Prefix → app, the one place to change when a new prefix is confirmed.
     * Keys are lower-case with everything but letters and digits removed, so
     * "WhatsApp Business", "whatsapp_business" and "whatsappbusiness" are the same.
     * The WhatsApp Business prefix is not confirmed on a real phone yet.
     */
    private val PREFIXES = mapOf(
        "phone" to CubeApp.PHONE,
        "whatsapp" to CubeApp.WHATSAPP,
        "whatsappbusiness" to CubeApp.WHATSAPP_BUSINESS,
        "businesswhatsapp" to CubeApp.WHATSAPP_BUSINESS,
        "whatsappbiz" to CubeApp.WHATSAPP_BUSINESS,
        "w4b" to CubeApp.WHATSAPP_BUSINESS,
    )

    // <prefix>_<yyyyMMdd>-<HHmmss>_<rest>[.<ext>]; the prefix is the shortest text before the date.
    private val PATTERN = Regex("""^(.+?)_(\d{8})-(\d{6})_(.*)$""")
    private val TIMESTAMP = DateTimeFormatter.ofPattern("uuuuMMddHHmmss").withResolverStyle(ResolverStyle.STRICT)

    fun appFor(prefix: String): CubeApp =
        PREFIXES[prefix.lowercase().filter { it.isLetterOrDigit() }] ?: CubeApp.OTHER

    fun parse(fileName: String, zone: ZoneId = ZoneId.systemDefault()): CubeFile? {
        val base = fileName.substringAfterLast('/').let { name ->
            val dot = name.lastIndexOf('.')
            // Strip a short extension only ("…_ashin Brdgn.amr"), not a dot inside a name.
            if (dot > 0 && name.length - dot in 2..6 && name.substring(dot + 1).all { it.isLetterOrDigit() })
                name.substring(0, dot) else name
        }
        val m = PATTERN.matchEntire(base) ?: return null
        val (prefix, date, time, rest) = m.destructured
        if (prefix.isBlank() || !prefix.any { it.isLetter() }) return null

        val startedAt = try {
            LocalDateTime.parse(date + time, TIMESTAMP).atZone(zone).toInstant().toEpochMilli()
        } catch (e: DateTimeParseException) {
            return null
        }

        // The whole remainder is the name (it may hold spaces and underscores);
        // Cube puts an extra "_" before a number ("phone_…__918943379345").
        val remainder = rest.trimStart('_').trim().replace(Regex("\\s+"), " ")
        val isNumber = remainder.isNotEmpty() && WhatsAppCallRules.looksLikePhoneNumber(remainder)
        return CubeFile(
            app = appFor(prefix),
            prefix = prefix,
            contactName = remainder.takeIf { it.isNotEmpty() && !isNumber },
            phoneRaw = remainder.takeIf { isNumber },
            startedAt = startedAt,
        )
    }
}

/**
 * Which audio files may be a phone call's recording. Pure (paths are relative to
 * primary storage, with '/'), so the rules are unit-tested.
 *
 *  - Cube ACR files of any app other than phone calls (whatsapp_ …) never count, anywhere.
 *  - Inside a Cube ACR folder only `phone_` files count, and only when Cube's folder is
 *    the phone-call recording folder (picked by hand, or the active one).
 *  - Every other file counts exactly as before.
 */
object PhoneRecordingFilter {

    private const val CUBE_DIR = "CubeCallRecorder"

    /** Any folder at or below a CubeCallRecorder folder. */
    fun isCubePath(relativePath: String): Boolean =
        relativePath.trim('/').split('/').any { it.equals(CUBE_DIR, ignoreCase = true) }

    fun isPhoneCallFile(relativePath: String, cubeIsPhoneFolder: Boolean): Boolean {
        val name = relativePath.substringAfterLast('/')
        val cube = CubeFileParser.parse(name)
        // Known non-phone Cube apps (WhatsApp, WhatsApp Business) never belong to a phone call.
        if (cube != null && cube.app != CubeApp.PHONE && cube.app != CubeApp.OTHER) return false
        if (isCubePath(relativePath.substringBeforeLast('/', ""))) {
            return cubeIsPhoneFolder && cube?.app == CubeApp.PHONE
        }
        return true
    }
}
