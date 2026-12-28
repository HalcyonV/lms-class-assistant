package com.example.domain

enum class SessionStatus(val labelFa: String) {
    SCHEDULED("زمان‌بندی شده"),
    JOINING("در حال اتصال"),
    ACTIVE_LISTENING("فعال (فقط شنونده)"),
    COMPLETED("پایان یافته"),
    CANCELLED("متوقف شده"),
    ERROR("خطا")
}

/**
 * Tracks the user's own attendance lifecycle independently from the server's class status.
 * Leaving a class sets [LEFT_BY_USER] and must NEVER mark the class ended on the server.
 */
enum class UserAttendanceStatus(val labelFa: String) {
    IDLE("وارد نشده"),
    JOINING("در حال اتصال"),
    ACTIVE_LISTENING("فعال (فقط شنونده)"),
    LEFT_BY_USER("خارج شده‌اید"),
    ERROR("خطا")
}

enum class AlarmScheduleType {
    EXACT,
    INEXACT,
    DISABLED,
    PAST_OR_DONE,
    NOT_SET
}

data class ScheduledAlarmEntry(
    val classId: String,
    val triggerAtMillis: Long,
    val isExact: Boolean
)

data class SchedulerSnapshot(
    val entries: Map<String, ScheduledAlarmEntry> = emptyMap(),
    val exactAlarmGranted: Boolean = true,
    val notificationsGranted: Boolean = true,
    val batteryUnrestricted: Boolean = false,
    val fullScreenIntentGranted: Boolean = true,
    val autoJoinEnabled: Boolean = true,
    val lastUpdatedMillis: Long = 0L
)

enum class LogCategory(val labelFa: String) {
    SYSTEM("سیستم"),
    AUTH("ورود و نشست"),
    SCHEDULE("برنامه کلاس‌ها"),
    SESSION("جلسه آنلاین"),
    MESSAGE("پیام چت"),
    DRY_RUN("آزمایش امن"),
    ERROR("خطا")
}

data class ClassSession(
    val id: String,
    val title: String,
    val startTimeMillis: Long,
    val endTimeMillis: Long,
    val joinUrl: String,
    val sourceDateLabel: String = "",
    val status: SessionStatus = SessionStatus.SCHEDULED,
    val greetingSent: Boolean = false,
    val closingSent: Boolean = false,
    val isDryRun: Boolean = false,
    val autoJoinEnabled: Boolean = true,
    val serverStatus: NodeRoomSessionState = NodeRoomSessionState.UNKNOWN,
    val userStatus: UserAttendanceStatus = UserAttendanceStatus.IDLE,
    val endedByInstructor: Boolean = false,
    val isSupplementary: Boolean = false
)

data class ActivityLogEntry(
    val id: Long = 0L,
    val timestampMillis: Long,
    val category: LogCategory,
    val message: String,
    val classTitle: String? = null,
    val isDryRun: Boolean = false
)

enum class OperationMode(val labelFa: String, val descriptionFa: String) {
    FULL_AUTO(
        "خودکار کامل",
        "ورود خودکار ۳ دقیقه قبل از کلاس"
    ),
    MANUAL_AUTO_CHAT(
        "دستی با پیام خودکار",
        "ورود دستی، صوت و پیام خودکار"
    )
}

object QuickCommentsDefaults {
    val DEFAULT_COMMENTS: List<String> = listOf(
        "سلام استاد وقتتون بخیر",
        "خسته نباشید استاد",
        "ممنون استاد",
        "صدا و تصویر واضح است",
        "صدا قطع و وصل می‌شود"
    )

    private const val SEPARATOR = "\u001F"

    fun encode(comments: List<String>): String {
        return comments
            .map { it.replace(SEPARATOR, " ").replace('\n', ' ').trim() }
            .filter { it.isNotEmpty() }
            .joinToString(SEPARATOR)
    }

    fun decode(raw: String?): List<String> {
        if (raw == null) return DEFAULT_COMMENTS
        val parsed = raw.split(SEPARATOR)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        return parsed.ifEmpty { DEFAULT_COMMENTS }
    }
}

data class AppSettings(
    val operationMode: OperationMode = OperationMode.FULL_AUTO,
    val autoJoinEnabled: Boolean = true,
    val greetingEnabled: Boolean = true,
    val joinAudioEnabled: Boolean = true,
    val extraBbbHost: String = "",
    val parserConfig: CalendarParserConfig = CalendarParserConfig(),
    val quickComments: List<String> = QuickCommentsDefaults.DEFAULT_COMMENTS,
    val confirmBeforeQuickComment: Boolean = true,
    val lastSyncMillis: Long = 0L,
    val greetingSettings: GreetingSettings = GreetingSettings(),
    val farewellSettings: FarewellSettings = FarewellSettings()
)

data class CalendarParserConfig(
    val eventRowSelector: String = ".dattime, .calendar-event, .fc-event, [data-event-id]",
    val titleSelector: String = ".event-title, .fc-title, .title, a[href*='/jaam/joinfuture/'], a[href*='/jaam/joinfast/']",
    val linkSelector: String = "a[href*='/jaam/joinfuture/'], a[href*='/jaam/joinfast/'], a[href*='/jaam/testroom'], a[href*='bigbluebutton'], a[href*='html5client']",
    val dateSelector: String = ".date, .event-date, [data-date], time, h1, h2, h3, h4"
)

enum class AppTab(val labelFa: String) {
    SCHEDULE("برنامه"),
    LOGS("گزارش"),
    SETTINGS("تنظیمات")
}

/**
 * Non-sensitive parser counters explaining why calendar links were accepted or rejected.
 */
data class CalendarParseDiagnostics(
    val dayHeadersCount: Int = 0,
    val emptyDaysCount: Int = 0,
    val totalLinksCount: Int = 0,
    val joinFutureHrefCount: Int = 0,
    val sessionTextPatternCount: Int = 0,
    val rejectedInvalidHrefCount: Int = 0,
    val rejectedInvalidTextCount: Int = 0,
    val rejectedNoDayHeaderCount: Int = 0,
    val firstRejectedSample: String = ""
)

/**
 * Strictly non-sensitive diagnostic snapshot for troubleshooting real-device issues.
 * NEVER stores usernames, passwords, session cookies, or personal text.
 */
data class DiagnosticSnapshot(
    val timestampMillis: Long = 0L,
    val stageFa: String = "",
    val loginResultFa: String = "",
    val userDisplayName: String = "",
    val extractedCount: Int = 0,
    val dayHeadersCount: Int = 0,
    val emptyDaysCount: Int = 0,
    val totalLinksCount: Int = 0,
    val joinFutureHrefCount: Int = 0,
    val sessionTextPatternCount: Int = 0,
    val rejectedInvalidHrefCount: Int = 0,
    val rejectedInvalidTextCount: Int = 0,
    val rejectedNoDayHeaderCount: Int = 0,
    val firstRejectedSample: String = "",
    val entryUrls: List<String> = emptyList(),
    val errorDetail: String = ""
) {
    fun buildCopyableText(): String = buildString {
        appendLine("گزارش تشخیصی نیمکت")
        if (timestampMillis > 0L) {
            appendLine("زمان: ${PersianTextUtils.formatTehranDateTime(timestampMillis)}")
        }
        appendLine("مرحله: ${stageFa.ifBlank { "نامشخص" }}")
        appendLine("نتیجه لاگین: ${loginResultFa.ifBlank { "بررسی نشده" }}")
        if (userDisplayName.isNotBlank()) {
            appendLine("نام کاربر: $userDisplayName")
        }
        appendLine("تعداد جلسات استخراج‌شده: $extractedCount")
        if (dayHeadersCount > 0 || emptyDaysCount > 0) {
            appendLine("سربرگ روز: $dayHeadersCount | روز خالی: $emptyDaysCount")
        }
        if (totalLinksCount > 0 || joinFutureHrefCount > 0 || sessionTextPatternCount > 0 ||
            rejectedInvalidHrefCount > 0 || rejectedInvalidTextCount > 0 || rejectedNoDayHeaderCount > 0
        ) {
            appendLine("کل لینک‌ها: $totalLinksCount | href joinfuture: $joinFutureHrefCount | متن هم‌قالب جلسه: $sessionTextPatternCount")
            appendLine("ردشده (href نامعتبر): $rejectedInvalidHrefCount | ردشده (متن نامعتبر): $rejectedInvalidTextCount | ردشده (بدون سربرگ روز): $rejectedNoDayHeaderCount")
        }
        if (firstRejectedSample.isNotBlank()) {
            appendLine("اولین نمونه ردشده: «$firstRejectedSample»")
        }
        if (entryUrls.isNotEmpty()) {
            appendLine("آدرس‌های ورود:")
            entryUrls.forEach { appendLine("- $it") }
        }
        if (errorDetail.isNotBlank()) {
            appendLine("جزئیات: $errorDetail")
        }
    }.trim()
}
