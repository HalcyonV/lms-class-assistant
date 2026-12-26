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

    /**
     * Normalizes Persian/Arabic letter variants (Yeh/Kaf), ZWNJ, diacritics, and repeated spaces.
     */
    fun normalizePersianForMatch(input: String): String {
        if (input.isBlank()) return ""
        val sb = StringBuilder(input.length)
        for (ch in toLatinDigits(input)) {
            when (ch) {
                '\u064A', '\u0649', '\u06D2', '\u06CC' -> sb.append('\u06CC') // ی
                '\u0643', '\u06A9' -> sb.append('\u06A9') // ک
                '\u0629' -> sb.append('\u0647') // ه
                '\u0622', '\u0623', '\u0625' -> sb.append('\u0627') // ا
                '\u200C', '\u200B', '\u200E', '\u200F', '\uFEFF' -> sb.append(' ') // ZWNJ / bidi
                in '\u064B'..'\u065F', '\u0670', '\u0640' -> Unit // harakat & tatweel
                else -> sb.append(ch.lowercaseChar())
            }
        }
        return sb.toString()
            .replace(Regex("[\\p{Punct}،؛؟!«»]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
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
