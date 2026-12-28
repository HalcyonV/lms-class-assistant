package com.example.domain

import java.util.Calendar
import java.util.Locale

/**
 * Execution mode configured independently for greeting (سلام) and farewell (خداحافظی).
 */
enum class ChatMessageMode(val labelFa: String) {
    OFF("خاموش"),
    CONFIRM("با تأیید"),
    AUTO("خودکار")
}

/**
 * Independent greeting (سلام) settings and default timing policy.
 *
 * Default policy:
 * - Text: «سلام استاد وقتتون بخیر»
 * - Mode: [ChatMessageMode.AUTO] during the first [DEFAULT_AUTO_WINDOW_MINUTES] (10) minutes,
 *   and [ChatMessageMode.CONFIRM] after that threshold.
 */
data class GreetingSettings(
    val mode: ChatMessageMode = ChatMessageMode.AUTO,
    val messageText: String = DEFAULT_GREETING_TEXT,
    val autoWindowMinutes: Int = DEFAULT_AUTO_WINDOW_MINUTES,
    val lateMode: ChatMessageMode = ChatMessageMode.CONFIRM
) {
    val sanitizedMessageText: String
        get() = messageText.trim().ifEmpty { DEFAULT_GREETING_TEXT }

    val sanitizedAutoWindowMinutes: Int
        get() = autoWindowMinutes.coerceIn(0, MAX_AUTO_WINDOW_MINUTES)

    /**
     * Resolves the effective greeting mode at [nowMillis] relative to class [startTimeMillis].
     * - [ChatMessageMode.OFF] and [ChatMessageMode.CONFIRM] apply unconditionally.
     * - [ChatMessageMode.AUTO] stays automatic strictly before [sanitizedAutoWindowMinutes]
     *   minutes after start, then switches to [lateMode] (default: [ChatMessageMode.CONFIRM]).
     */
    fun effectiveMode(startTimeMillis: Long, nowMillis: Long): ChatMessageMode {
        if (mode != ChatMessageMode.AUTO) return mode
        val thresholdMillis = sanitizedAutoWindowMinutes * 60_000L
        val isLate = OngoingSessionPolicy.isLateJoin(
            startTimeMillis = startTimeMillis,
            nowMillis = nowMillis,
            thresholdMillis = thresholdMillis
        )
        return if (isLate) lateMode else ChatMessageMode.AUTO
    }

    /**
     * Produces a clear live Persian summary of the greeting behavior for display in Settings.
     */
    fun summaryFa(): String = when (mode) {
        ChatMessageMode.OFF -> "پیام سلام ارسال نمی‌شود."
        ChatMessageMode.CONFIRM -> "هنگام ورود به کلاس، پیش از ارسال «$sanitizedMessageText» از شما تأیید گرفته می‌شود."
        ChatMessageMode.AUTO -> {
            val win = snapAutoWindowMinutes(autoWindowMinutes)
            val lateAction = if (lateMode == ChatMessageMode.OFF) {
                "ارسال نمی‌شود"
            } else {
                "با تأیید شما ارسال می‌شود"
            }
            val winFa = PersianTextUtils.toPersianDigits(win.toString())
            "در $winFa دقیقه اول کلاس، «$sanitizedMessageText» خودکار ارسال می‌شود و پس از آن $lateAction."
        }
    }

    companion object {
        const val DEFAULT_GREETING_TEXT = "سلام استاد وقتتون بخیر"
        val GREETING_PRESETS: List<String> = listOf(
            "سلام استاد وقتتون بخیر",
            "سلام، وقت بخیر",
            "سلام استاد، درود",
            "سلام به همگی"
        )
        val LATE_MODE_OPTIONS: List<ChatMessageMode> = listOf(
            ChatMessageMode.CONFIRM,
            ChatMessageMode.OFF
        )
        const val DEFAULT_AUTO_WINDOW_MINUTES = 10
        const val MIN_AUTO_WINDOW_MINUTES = 5
        const val MAX_SLIDER_AUTO_WINDOW_MINUTES = 30
        const val AUTO_WINDOW_STEP_MINUTES = 5
        const val MAX_AUTO_WINDOW_MINUTES = 180

        /**
         * Snaps [minutes] to the nearest valid 5-minute step within [MIN_AUTO_WINDOW_MINUTES]..[MAX_SLIDER_AUTO_WINDOW_MINUTES].
         */
        fun snapAutoWindowMinutes(minutes: Int): Int {
            val clamped = minutes.coerceIn(MIN_AUTO_WINDOW_MINUTES, MAX_SLIDER_AUTO_WINDOW_MINUTES)
            val offset = clamped - MIN_AUTO_WINDOW_MINUTES
            val stepped = ((offset + AUTO_WINDOW_STEP_MINUTES / 2) / AUTO_WINDOW_STEP_MINUTES) * AUTO_WINDOW_STEP_MINUTES
            return (MIN_AUTO_WINDOW_MINUTES + stepped).coerceIn(MIN_AUTO_WINDOW_MINUTES, MAX_SLIDER_AUTO_WINDOW_MINUTES)
        }
    }
}

/**
 * Independent farewell (خداحافظی) settings and configurable trigger thresholds.
 *
 * Defaults:
 * - Text: «خسته نباشید»
 * - Mode: [ChatMessageMode.AUTO]
 * - Trigger: [DEFAULT_REQUIRED_DISTINCT_SENDERS] (3) distinct people within [DEFAULT_WINDOW_SECONDS] (60) seconds.
 */
data class FarewellSettings(
    val mode: ChatMessageMode = ChatMessageMode.AUTO,
    val messageText: String = DEFAULT_FAREWELL_TEXT,
    val requiredDistinctSenders: Int = DEFAULT_REQUIRED_DISTINCT_SENDERS,
    val windowSeconds: Int = DEFAULT_WINDOW_SECONDS
) {
    val sanitizedMessageText: String
        get() = messageText.trim().ifEmpty { DEFAULT_FAREWELL_TEXT }

    val sanitizedRequiredDistinctSenders: Int
        get() = requiredDistinctSenders.coerceIn(MIN_DISTINCT_SENDERS, MAX_DISTINCT_SENDERS)

    val sanitizedWindowSeconds: Int
        get() = windowSeconds.coerceIn(MIN_WINDOW_SECONDS, MAX_WINDOW_SECONDS)

    val windowMillis: Long
        get() = sanitizedWindowSeconds * 1000L

    /**
     * Produces a clear live Persian summary of the farewell behavior for display in Settings.
     */
    fun summaryFa(): String = when (mode) {
        ChatMessageMode.OFF -> "پیام خداحافظی ارسال نمی‌شود."
        ChatMessageMode.CONFIRM -> "پس از پیام ${PersianTextUtils.toPersianDigits(sanitizedRequiredDistinctSenders.toString())} نفر مختلف در ${PersianTextUtils.toPersianDigits(sanitizedWindowSeconds.toString())} ثانیه، پیش از ارسال «$sanitizedMessageText» از شما تأیید گرفته می‌شود."
        ChatMessageMode.AUTO -> "پس از پیام ${PersianTextUtils.toPersianDigits(sanitizedRequiredDistinctSenders.toString())} نفر مختلف در ${PersianTextUtils.toPersianDigits(sanitizedWindowSeconds.toString())} ثانیه، «$sanitizedMessageText» خودکار ارسال می‌شود."
    }

    companion object {
        const val DEFAULT_FAREWELL_TEXT = "خسته نباشید"
        val FAREWELL_PRESETS: List<String> = listOf(
            "خسته نباشید",
            "خداقوت",
            "ممنون استاد",
            "خسته نباشید استاد"
        )
        const val DEFAULT_REQUIRED_DISTINCT_SENDERS = 3
        const val DEFAULT_WINDOW_SECONDS = 60
        const val MIN_DISTINCT_SENDERS = 1
        const val MAX_DISTINCT_SENDERS = 50
        const val MIN_WINDOW_SECONDS = 5
        const val MAX_WINDOW_SECONDS = 600

        /**
         * Returns a Persian validation error when [raw] is blank, or null if valid.
         */
        fun validateMessageText(raw: String): String? =
            if (raw.trim().isEmpty()) "متن پیام نمی‌تواند خالی باشد" else null

        /**
         * Parses positive integer people-count input (accepting Persian or Latin digits).
         * Returns `(parsedValue, errorMessage)` with exactly one non-null element.
         */
        fun validateDistinctSenders(raw: String): Pair<Int?, String?> {
            val latin = PersianTextUtils.toLatinDigits(raw).trim()
            if (latin.isEmpty()) return null to "تعداد نفرات را وارد کنید"
            val parsed = latin.toIntOrNull() ?: return null to "فقط عدد صحیح وارد کنید"
            if (parsed <= 0) return null to "باید عددی مثبت باشد"
            if (parsed < MIN_DISTINCT_SENDERS || parsed > MAX_DISTINCT_SENDERS) {
                return null to "مقدار مجاز: $MIN_DISTINCT_SENDERS تا $MAX_DISTINCT_SENDERS نفر"
            }
            return parsed to null
        }

        /**
         * Parses positive integer time-window input in seconds (accepting Persian or Latin digits).
         * Returns `(parsedValue, errorMessage)` with exactly one non-null element.
         */
        fun validateWindowSeconds(raw: String): Pair<Int?, String?> {
            val latin = PersianTextUtils.toLatinDigits(raw).trim()
            if (latin.isEmpty()) return null to "بازه زمانی را وارد کنید"
            val parsed = latin.toIntOrNull() ?: return null to "فقط عدد صحیح وارد کنید"
            if (parsed <= 0) return null to "باید عددی مثبت باشد"
            if (parsed < MIN_WINDOW_SECONDS || parsed > MAX_WINDOW_SECONDS) {
                return null to "مقدار مجاز: $MIN_WINDOW_SECONDS تا $MAX_WINDOW_SECONDS ثانیه"
            }
            return parsed to null
        }
    }
}

/**
 * Durable per-(class, date) greeting/farewell sent flags.
 */
data class SessionMessageFlags(
    val flagKey: String,
    val classKey: String,
    val dateKey: String,
    val greetingSent: Boolean = false,
    val farewellSent: Boolean = false,
    val updatedAtMillis: Long = 0L
)

/**
 * Deterministic key builder for durable greeting/farewell sent flags.
 * Key format: `<stableClassKey>|<dateKey>`.
 *
 * - Prefers the lowercased 32-char hex from `/jaam/joinfuture/` or `/jaam/joinfast/`
 *   so link updates (e.g. trailing number or uppercase hex) map to the same session.
 * - Combines with Tehran Jalali calendar date (`YYYY-MM-DD`) so recurring sessions
 *   on different dates never block each other.
 */
object SessionMessageFlagKey {

    fun stableClassKey(sessionId: String, joinUrl: String = ""): String {
        val hex = if (joinUrl.isNotBlank()) LmsCalendarParser.extractNormalizedSessionHex(joinUrl) else null
        return when {
            hex != null -> "hex_$hex"
            sessionId.isNotBlank() -> sessionId.trim().lowercase(Locale.US)
            else -> "unknown"
        }
    }

    fun dateKeyFromEpochMillis(epochMillis: Long): String {
        if (epochMillis <= 0L) return "nodate"
        val cal = Calendar.getInstance(PersianTextUtils.TEHRAN_TIME_ZONE).apply {
            timeInMillis = epochMillis
        }
        val jalali = JalaliDateConverter.gregorianToJalali(
            cal.get(Calendar.YEAR),
            cal.get(Calendar.MONTH) + 1,
            cal.get(Calendar.DAY_OF_MONTH)
        )
        return String.format(Locale.US, "%04d-%02d-%02d", jalali.year, jalali.month, jalali.day)
    }

    fun resolveDateKey(startTimeMillis: Long, sourceDateLabel: String = ""): String {
        if (startTimeMillis > 0L) {
            return dateKeyFromEpochMillis(startTimeMillis)
        }
        val normalizedLabel = PersianTextUtils.toLatinDigits(sourceDateLabel)
            .replace(Regex("\\s+"), "-")
            .trim()
            .lowercase(Locale.US)
        return normalizedLabel.ifBlank { "nodate" }
    }

    fun buildKey(
        sessionId: String,
        joinUrl: String = "",
        startTimeMillis: Long = 0L,
        sourceDateLabel: String = ""
    ): String {
        val clsKey = stableClassKey(sessionId, joinUrl)
        val dateKey = resolveDateKey(startTimeMillis, sourceDateLabel)
        return "$clsKey|$dateKey"
    }

    fun buildKey(session: ClassSession): String = buildKey(
        sessionId = session.id,
        joinUrl = session.joinUrl,
        startTimeMillis = session.startTimeMillis,
        sourceDateLabel = session.sourceDateLabel
    )
}
