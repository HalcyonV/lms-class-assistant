package com.example.domain

import java.util.Calendar

data class SimpleDateYmd(val year: Int, val month: Int, val day: Int)

/**
 * Pure-Kotlin Jalali (Shamsi) <-> Gregorian calendar converter compatible with API 24+
 * without requiring core library desugaring.
 */
object JalaliDateConverter {

    private val JALALI_MONTH_NAMES = arrayOf(
        "فروردین", "اردیبهشت", "خرداد",
        "تیر", "مرداد", "شهریور",
        "مهر", "آبان", "آذر",
        "دی", "بهمن", "اسفند"
    )

    private val MONTH_NAME_TO_NUMBER: List<Pair<String, Int>> = listOf(
        "فروردین" to 1,
        "اردیبهشت" to 2,
        "خرداد" to 3,
        "تیر" to 4,
        "مرداد" to 5,
        "شهریور" to 6,
        "مهر" to 7,
        "آبان" to 8,
        "آذر" to 9,
        "دی" to 10,
        "بهمن" to 11,
        "اسفند" to 12
    ).map { (name, num) -> PersianTextUtils.normalizePersianForMatch(name) to num }

    private val PERSIAN_MONTH_REGEX = Regex(
        "(?:^|\\s)(?:(شنبه|یک\\s*شنبه|دو\\s*شنبه|سه\\s*شنبه|چهار\\s*شنبه|پنج\\s*شنبه|جمعه)\\s*[-–—]?\\s*)?(\\d{1,2})\\s+(فروردین|اردیبهشت|خرداد|تیر|مرداد|شهریور|مهر|ابان|آبان|اذر|آذر|دی|بهمن|اسفند)(?:\\s*ماه)?\\s+(\\d{4})(?:\\s|$)"
    )

    fun monthName(month: Int): String {
        return JALALI_MONTH_NAMES.getOrElse(month - 1) { "" }
    }

    /**
     * Resolves a Persian month name (with optional Arabic variants or «آ»/«ا») to 1..12.
     */
    fun monthNumberFromPersianName(rawName: String): Int? {
        val norm = PersianTextUtils.normalizePersianForMatch(rawName)
        return MONTH_NAME_TO_NUMBER.firstOrNull { it.first == norm }?.second
    }

    /**
     * Expands a 2-digit Jalali year (e.g. 05 -> 1405, 99 -> 1399) or validates a 4-digit year.
     */
    fun normalizeJalaliYear(rawYear: Int): Int? = when {
        rawYear in 1300..1500 -> rawYear
        rawYear in 0..69 -> 1400 + rawYear
        rawYear in 70..99 -> 1300 + rawYear
        else -> null
    }

    /**
     * Validates a Jalali date accurately using round-trip conversion (handles leap Esfand).
     */
    fun isValidJalaliDate(year: Int, month: Int, day: Int): Boolean {
        if (year !in 1300..1500 || month !in 1..12 || day !in 1..31) return false
        if (month in 7..11 && day > 30) return false
        if (month == 12 && day > 30) return false
        val g = jalaliToGregorian(year, month, day)
        val back = gregorianToJalali(g.year, g.month, g.day)
        return back.year == year && back.month == month && back.day == day
    }

    fun dayOfWeekName(calendarDayOfWeek: Int): String = when (calendarDayOfWeek) {
        Calendar.SATURDAY -> "شنبه"
        Calendar.SUNDAY -> "یکشنبه"
        Calendar.MONDAY -> "دوشنبه"
        Calendar.TUESDAY -> "سه‌شنبه"
        Calendar.WEDNESDAY -> "چهارشنبه"
        Calendar.THURSDAY -> "پنجشنبه"
        Calendar.FRIDAY -> "جمعه"
        else -> ""
    }

    /**
     * Parses Persian named-month headers such as:
     * "یک‌شنبه - 6 دی ماه 1405", "دوشنبه - ۷ دی ۱۴۰۵", "6 دی ماه 1405".
     */
    fun parseJalaliHeaderDate(raw: String): SimpleDateYmd? {
        if (raw.isBlank() || raw.length > 140) return null
        val normalized = PersianTextUtils.normalizePersianForMatch(raw)
        val match = PERSIAN_MONTH_REGEX.find(normalized) ?: return null
        val day = match.groupValues[2].toIntOrNull() ?: return null
        val monthToken = match.groupValues[3]
        val year = match.groupValues[4].toIntOrNull() ?: return null
        val month = MONTH_NAME_TO_NUMBER.firstOrNull { it.first == monthToken }?.second ?: return null
        if (year !in 1300..1500 || month !in 1..12 || day !in 1..31) return null
        return SimpleDateYmd(year, month, day)
    }

    fun jalaliToGregorian(jyInput: Int, jm: Int, jd: Int): SimpleDateYmd {
        val gyBase: Int
        var jy = jyInput
        if (jy > 979) {
            gyBase = 1600
            jy -= 979
        } else {
            gyBase = 621
        }
        var days = (365 * jy) + ((jy / 33) * 8) + (((jy % 33) + 3) / 4) + 78 + jd +
            if (jm < 7) (jm - 1) * 31 else ((jm - 7) * 30) + 186
        var gy = gyBase + 400 * (days / 146097)
        days %= 146097
        if (days > 36524) {
            gy += 100 * (--days / 36524)
            days %= 36524
            if (days >= 365) days++
        }
        gy += 4 * (days / 1461)
        days %= 1461
        if (days > 365) {
            gy += ((days - 1) / 365)
            days = (days - 1) % 365
        }
        var gd = days + 1
        val salA = intArrayOf(
            0, 31, if ((gy % 4 == 0 && gy % 100 != 0) || (gy % 400 == 0)) 29 else 28,
            31, 30, 31, 30, 31, 31, 30, 31, 30, 31
        )
        var gm = 0
        while (gm < 13 && gd > salA[gm]) {
            gd -= salA[gm]
            gm++
        }
        return SimpleDateYmd(gy, gm, gd)
    }

    fun gregorianToJalali(gyInput: Int, gm: Int, gd: Int): SimpleDateYmd {
        val gdm = intArrayOf(0, 31, 59, 90, 120, 151, 181, 212, 243, 273, 304, 334)
        val jyBase: Int
        var gy = gyInput
        if (gy > 1600) {
            jyBase = 979
            gy -= 1600
        } else {
            jyBase = 0
            gy -= 621
        }
        val gy2 = if (gm > 2) gy + 1 else gy
        var days = (365 * gy) + ((gy2 + 3) / 4) - ((gy2 + 99) / 100) + ((gy2 + 399) / 400) - 80 +
            gd + gdm[gm - 1]
        var jy = jyBase + 33 * (days / 12053)
        days %= 12053
        jy += 4 * (days / 1461)
        days %= 1461
        if (days > 365) {
            jy += ((days - 1) / 365)
            days = (days - 1) % 365
        }
        val jm: Int
        val jd: Int
        if (days < 186) {
            jm = 1 + (days / 31)
            jd = 1 + (days % 31)
        } else {
            jm = 7 + ((days - 186) / 30)
            jd = 1 + ((days - 186) % 30)
        }
        return SimpleDateYmd(jy, jm, jd)
    }

    /**
     * Builds epoch milliseconds in Asia/Tehran for either a Gregorian (year >= 1900) or Jalali date.
     */
    fun toTehranEpochMillis(
        year: Int,
        month: Int,
        day: Int,
        hour: Int,
        minute: Int
    ): Long {
        val gregorian = if (year in 1300..1500) {
            jalaliToGregorian(year, month, day)
        } else {
            SimpleDateYmd(year, month, day)
        }
        val cal = Calendar.getInstance(PersianTextUtils.TEHRAN_TIME_ZONE).apply {
            set(Calendar.YEAR, gregorian.year)
            set(Calendar.MONTH, (gregorian.month - 1).coerceIn(0, 11))
            set(Calendar.DAY_OF_MONTH, gregorian.day.coerceIn(1, 31))
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }
}
