package com.example.domain

import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.TimeZone

object PersianTextUtils {
    val TEHRAN_TIME_ZONE: TimeZone = TimeZone.getTimeZone("Asia/Tehran")
    const val TEHRAN_ZONE_ID: String = "Asia/Tehran"

    private val PERSIAN_DIGITS = charArrayOf('۰', '۱', '۲', '۳', '۴', '۵', '۶', '۷', '۸', '۹')
    private val ARABIC_DIGITS = charArrayOf('٠', '١', '٢', '٣', '٤', '٥', '٦', '٧', '٨', '٩')

    /**
     * Converts Persian and Arabic-Indic digits into ASCII digits ('0'..'9').
     */
    fun toLatinDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            val pIdx = PERSIAN_DIGITS.indexOf(ch)
            val aIdx = if (pIdx == -1) ARABIC_DIGITS.indexOf(ch) else -1
            when {
                pIdx != -1 -> sb.append(('0'.code + pIdx).toChar())
                aIdx != -1 -> sb.append(('0'.code + aIdx).toChar())
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    /**
     * Converts ASCII digits ('0'..'9') into Persian digits for UI display.
     */
    fun toPersianDigits(input: String): String {
        val sb = StringBuilder(input.length)
        for (ch in input) {
            if (ch in '0'..'9') {
                sb.append(PERSIAN_DIGITS[ch - '0'])
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun isBidiControl(codePoint: Int): Boolean = when (codePoint) {
        0x061C, // ALM (Arabic Letter Mark)
        0x200E, // LRM
        0x200F, // RLM
        0xFEFF, // BOM / ZWNBSP
        0x00AD, // Soft hyphen
        in 0x202A..0x202E, // LRE, RLE, PDF, LRO, RLO
        in 0x2066..0x2069  // LRI, RLI, FSI, PDI
        -> true
        else -> false
    }

    fun isEmojiCodePoint(codePoint: Int): Boolean = when {
        codePoint in 0x1F000..0x1FAFF -> true // Emoticons, pictographs, flags, supplemental symbols
        codePoint in 0x1F3FB..0x1F3FF -> true // Skin-tone modifiers
        codePoint in 0x2600..0x27BF -> true   // Misc symbols & dingbats
        codePoint in 0x2300..0x23FF -> true   // Misc technical emoji (clock, hourglass, etc.)
        codePoint in 0x2B00..0x2BFF -> true   // Misc arrows/stars/squares
        codePoint == 0xFE0E || codePoint == 0xFE0F -> true // Variation selectors
        codePoint == 0x200D -> true           // ZWJ
        codePoint == 0x20E3 -> true           // Combining enclosing keycap
        codePoint in 0xE0020..0xE007F -> true // Emoji tag sequence characters
        codePoint > 0xFFFF && Character.getType(codePoint) == Character.OTHER_SYMBOL.toInt() -> true
        else -> false
    }

    /**
     * Strips Bidi directional control characters and emoji/pictograph sequences
     * (including skin-tone modifiers, variation selectors, ZWJ, and keycaps).
     */
    fun stripBidiAndEmoji(input: String): String {
        if (input.isEmpty()) return ""
        val sb = StringBuilder(input.length)
        var i = 0
        while (i < input.length) {
            val cp = input.codePointAt(i)
            val charCount = Character.charCount(cp)
            if (!isBidiControl(cp) && !isEmojiCodePoint(cp)) {
                sb.appendCodePoint(cp)
            }
            i += charCount
        }
        return sb.toString()
    }

    /**
     * Normalizes Persian/Arabic letter variants (Yeh/Kaf), ZWNJ, Bidi controls, emoji,
     * diacritics, and repeated spaces.
     */
    fun normalizePersianForMatch(input: String): String {
        if (input.isBlank()) return ""
        val latin = toLatinDigits(input)
        val sb = StringBuilder(latin.length)
        var i = 0
        while (i < latin.length) {
            val cp = latin.codePointAt(i)
            val charCount = Character.charCount(cp)
            when {
                isBidiControl(cp) -> Unit // Drop invisible Bidi markers without splitting words
                isEmojiCodePoint(cp) -> sb.append(' ') // Prevent emoji from inflating word count or fusing adjacent words
                cp == 0x064A || cp == 0x0649 || cp == 0x06D2 || cp == 0x06CC -> sb.append('\u06CC') // ی
                cp == 0x0643 || cp == 0x06A9 -> sb.append('\u06A9') // ک
                cp == 0x0629 -> sb.append('\u0647') // ه
                cp == 0x0622 || cp == 0x0623 || cp == 0x0625 -> sb.append('\u0627') // ا
                cp == 0x200C || cp == 0x200B || cp == 0x00A0 || cp == 0x202F -> sb.append(' ') // ZWNJ / ZWSP / NBSP
                cp in 0x0610..0x061A || cp in 0x064B..0x065F || cp == 0x0670 || cp in 0x06D6..0x06ED || cp == 0x0640 -> Unit // diacritics, U+0654 hamza-above, harakat & tatweel
                else -> sb.appendCodePoint(Character.toLowerCase(cp))
            }
            i += charCount
        }
        return sb.toString()
            .replace(Regex("[\\p{Punct}،؛؟!«»]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    /**
     * Normalizes both [haystack] and [needle] identically before substring matching.
     */
    fun matchesNormalized(haystack: String, needle: String): Boolean {
        val normNeedle = normalizePersianForMatch(needle)
        if (normNeedle.isEmpty()) return false
        return normalizePersianForMatch(haystack).contains(normNeedle)
    }

    /**
     * Counts meaningful words after stripping Bidi control characters, emoji, and punctuation.
     */
    fun countWordsForMatch(input: String): Int {
        val normalized = normalizePersianForMatch(input)
        if (normalized.isEmpty()) return 0
        return normalized.split(' ').count { it.isNotBlank() }
    }

    fun formatTehranTime(epochMillis: Long, persianDigits: Boolean = true): String {
        val fmt = SimpleDateFormat("HH:mm", Locale.US).apply {
            timeZone = TEHRAN_TIME_ZONE
        }
        val text = fmt.format(Date(epochMillis))
        return if (persianDigits) toPersianDigits(text) else text
    }

    fun formatTehranDateTime(epochMillis: Long, persianDigits: Boolean = true): String {
        val cal = Calendar.getInstance(TEHRAN_TIME_ZONE).apply { timeInMillis = epochMillis }
        val jalali = JalaliDateConverter.gregorianToJalali(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
        val dateStr = String.format(Locale.US, "%04d/%02d/%02d", jalali.year, jalali.month, jalali.day)
        val timeStr = formatTehranTime(epochMillis, persianDigits = false)
        val combined = "$dateStr - $timeStr"
        return if (persianDigits) toPersianDigits(combined) else combined
    }

    fun formatTehranJalaliDate(epochMillis: Long, persianDigits: Boolean = true): String {
        val cal = Calendar.getInstance(TEHRAN_TIME_ZONE).apply { timeInMillis = epochMillis }
        val jalali = JalaliDateConverter.gregorianToJalali(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
        val monthName = JalaliDateConverter.monthName(jalali.month)
        val dayName = JalaliDateConverter.dayOfWeekName(cal.get(Calendar.DAY_OF_WEEK))
        val text = "$dayName ${jalali.day} $monthName"
        return if (persianDigits) toPersianDigits(text) else text
    }

    fun formatDurationRemaining(deltaMillis: Long): String {
        if (deltaMillis <= 0L) return "هم‌اکنون"
        val totalMinutes = deltaMillis / 60_000L
        val days = totalMinutes / (24 * 60)
        val hours = (totalMinutes % (24 * 60)) / 60
        val minutes = totalMinutes % 60
        val raw = when {
            days > 0 -> "$days روز و $hours ساعت"
            hours > 0 && minutes > 0 -> "$hours ساعت و $minutes دقیقه"
            hours > 0 -> "$hours ساعت"
            minutes > 0 -> "$minutes دقیقه"
            else -> "کمتر از ۱ دقیقه"
        }
        return toPersianDigits(raw)
    }

    fun maskUsername(username: String): String {
        val clean = username.trim()
        if (clean.length <= 4) return "****"
        return "${clean.take(2)}***${clean.takeLast(2)}"
    }
}
