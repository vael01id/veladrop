package com.veladrop.app.service

/**
 * Pure Kotlin OTP code extractor (4-8 digits) with multilingual EN + ID context matching.
 * Avoids false positives on calendar years, dates, times, prices, and phone numbers.
 */
object OtpExtractor {
    private val keywords = listOf(
        "otp", "code", "kode", "verif", "pin", "token", "passcode",
        "login", "masuk", "auth", "security", "keamanan", "rahasia",
        "konfirm", "confirm", "sandi", "one-time", "onetime", "2fa", "mfa",
    )

    private fun isValidBoundary(prev: Char?, next: Char?, next2: Char?): Boolean {
        val okPrev = prev == null || (!prev.isLetterOrDigit() && prev !in charArrayOf('+', '.', ',', '/', ':'))
        val isDecimalDot = (next == '.' || next == ',') && (next2?.isDigit() == true)
        val okNext = next == null || (!next.isLetterOrDigit() && !isDecimalDot && next !in charArrayOf('/', ':'))
        return okPrev && okNext
    }

    fun extract(title: String, text: String): String? {
        val combined = "$title $text"
        val lower = combined.lowercase()
        if (keywords.none { lower.contains(it) }) return null

        var i = 0
        while (i < combined.length) {
            if (combined[i].isDigit()) {
                val start = i
                val sb = StringBuilder()
                var end = i
                while (end < combined.length) {
                    val c = combined[end]
                    if (c.isDigit()) {
                        sb.append(c)
                        end++
                    } else if (
                        (c == '-' || c == ' ') &&
                        sb.length == 3 &&
                        end + 3 < combined.length &&
                        combined[end + 1].isDigit() &&
                        combined[end + 2].isDigit() &&
                        combined[end + 3].isDigit() &&
                        (end + 4 >= combined.length || !combined[end + 4].isDigit())
                    ) {
                        sb.append(combined[end + 1])
                        sb.append(combined[end + 2])
                        sb.append(combined[end + 3])
                        end += 4
                        break
                    } else {
                        break
                    }
                }
                val prev = if (start > 0) combined[start - 1] else null
                val next = if (end < combined.length) combined[end] else null
                val next2 = if (end + 1 < combined.length) combined[end + 1] else null
                val digits = sb.toString()
                if (digits.length in 4..8 && isValidBoundary(prev, next, next2)) {
                    val isYear = digits.length == 4 && (digits.toIntOrNull() in 2020..2039)
                    if (!isYear) return digits
                }
                i = end
            } else {
                i++
            }
        }
        return null
    }
}
