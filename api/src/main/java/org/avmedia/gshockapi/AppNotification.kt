package org.avmedia.gshockapi

import androidx.annotation.Keep

/**
 * The category byte (frame byte 6). What the watch reads for each value: 0 other, 1 incoming call, 2 missed call,
 * 3 voicemail, 4 social/chat, 5 schedule and alarm, 6 e-mail (7 news, 8 health, 9 business, 10 location,
 * 11 entertainment, 12 condition, 13 advertisement have no entry here). The names are kept for compatibility:
 * use [PHONE_CALL_URGENT] for a ringing call and [EMAIL_SMS] for e-mail; [EMAIL] (3) shows as voicemail.
 */
@Keep
enum class NotificationType(val value: Int) {
    GENERIC(0),
    PHONE_CALL_URGENT(1),
    PHONE_CALL(2),
    EMAIL(3),
    MESSAGE(4),
    CALENDAR(5),
    EMAIL_SMS(6),
    NEWS(7),
    HEALTH(8),
    BUSINESS(9),
    LOCATION(10),
    ENTERTAINMENT(11),
    CONDITION(12),
    ADVERTISEMENT(13),
}

@Keep
data class AppNotification(
    val type: NotificationType,
    val timestamp: String,
    val app: String,
    val title: String,
    val text: String,
    val shortText: String = "",
    /** The watch's notification id (frame bytes 0-3, low byte first); 0 = not set yet, [NotificationIds.assign] gives one. */
    val id: Int = 0,
) {
    companion object {
        private const val MAX_TEXT_BYTES = 193
        private const val MAX_SHORT_TEXT_BYTES = 40
        private const val MAX_COMBINED_BYTES = 206

        fun create(
            type: NotificationType,
            timestamp: String,
            app: String,
            title: String,
            text: String,
            shortText: String = "",
        ): AppNotification {
            val truncatedShortText = truncateUtf8Bytes(shortText, MAX_SHORT_TEXT_BYTES)
            val truncatedText = truncateUtf8Bytes(text, MAX_TEXT_BYTES)
            val adjustedText = adjustTextLength(truncatedText, truncatedShortText)

            return AppNotification(
                type = type,
                timestamp = timestamp,
                app = app,
                title = title,
                text = adjustedText,
                shortText = truncatedShortText,
            )
        }

        /** [input] cut to at most [maxBytes] UTF-8 bytes at a character boundary (a cut inside a character would add a replacement mark). */
        internal fun truncateUtf8Bytes(
            input: String,
            maxBytes: Int,
        ): String {
            if (input.encodeToByteArray().size <= maxBytes) return input
            val out = StringBuilder()
            var used = 0
            for (cp in input.codePoints().toArray()) {
                val n = String(Character.toChars(cp)).encodeToByteArray().size
                if (used + n > maxBytes) break
                out.appendCodePoint(cp)
                used += n
            }
            return out.toString()
        }

        private fun adjustTextLength(
            text: String,
            shortText: String,
        ): String {
            val textBytes = text.encodeToByteArray()
            val shortTextBytes = shortText.encodeToByteArray()
            val totalBytes = textBytes.size + shortTextBytes.size

            return if (totalBytes > MAX_COMBINED_BYTES) {
                val allowedTextBytes = (MAX_COMBINED_BYTES - shortTextBytes.size).coerceAtLeast(0)
                truncateUtf8Bytes(text, allowedTextBytes)
            } else {
                text
            }
        }
    }

    fun toMap(): Map<String, Any> =
        mapOf(
            "type" to type,
            "timestamp" to timestamp,
            "app" to app,
            "title" to title,
            "text" to text,
            "short_text" to shortText,
            "id" to id,
        )
}
