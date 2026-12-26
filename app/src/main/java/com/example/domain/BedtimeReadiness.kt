package com.example.domain

enum class ReadinessStatus(val labelFa: String) {
    READY("آماده"),
    MISSING("نیازمند فعال‌سازی"),
    UNKNOWN("نیازمند بررسی")
}

enum class ReadinessItemId {
    LMS_LOGIN,
    EXACT_ALARM,
    FULL_SCREEN_INTENT,
    BATTERY_UNRESTRICTED,
    NOTIFICATIONS
}

enum class LmsLoginCheckState {
    VERIFIED,
    FAILED,
    UNKNOWN
}

data class ReadinessItem(
    val id: ReadinessItemId,
    val titleFa: String,
    val status: ReadinessStatus,
    val detailFa: String,
    val actionLabelFa: String
)

data class BedtimeReadinessReport(
    val items: List<ReadinessItem>
) {
    val readyCount: Int get() = items.count { it.status == ReadinessStatus.READY }
    val allReady: Boolean get() = items.isNotEmpty() && items.all { it.status == ReadinessStatus.READY }
    val hasIssues: Boolean get() = items.any { it.status != ReadinessStatus.READY }
}

/**
 * Pure evaluator converting raw system/login checks into honest readiness items.
 * Never reports [ReadinessStatus.READY] when a check is null/unknown or stale.
 */
object BedtimeReadinessEvaluator {
    const val MAX_LOGIN_VERIFICATION_AGE_MILLIS: Long = 12 * 60 * 60_000L

    fun evaluate(
        hasCredentials: Boolean,
        loginCheckState: LmsLoginCheckState,
        loginVerifiedAtMillis: Long,
        exactAlarmGranted: Boolean?,
        fullScreenIntentGranted: Boolean?,
        batteryUnrestricted: Boolean?,
        notificationsGranted: Boolean?,
        nowMillis: Long = System.currentTimeMillis()
    ): BedtimeReadinessReport {
        val loginItem = evaluateLogin(
            hasCredentials = hasCredentials,
            loginCheckState = loginCheckState,
            loginVerifiedAtMillis = loginVerifiedAtMillis,
            nowMillis = nowMillis
        )
        val exactAlarmItem = evaluatePermission(
            id = ReadinessItemId.EXACT_ALARM,
            titleFa = "آلارم دقیق",
            granted = exactAlarmGranted,
            readyDetail = "بیدار شدن دقیق ۳ دقیقه قبل از شروع کلاس فعال است.",
            missingDetail = "خاموش است؛ بدون آن آلارم ممکن است با تأخیر اجرا شود.",
            unknownDetail = "وضعیت مجوز آلارم دقیق قابل بررسی نبود؛ آن را بررسی کنید.",
            actionLabel = "فعال‌سازی"
        )
        val fullScreenItem = evaluatePermission(
            id = ReadinessItemId.FULL_SCREEN_INTENT,
            titleFa = "نمایش تمام‌صفحه روی قفل",
            granted = fullScreenIntentGranted,
            readyDetail = "باز شدن خودکار صفحه جلسه روی صفحه قفل فعال است.",
            missingDetail = "خاموش است؛ صفحه جلسه بدون باز کردن قفل گوشی باز نمی‌شود.",
            unknownDetail = "وضعیت نمایش تمام‌صفحه قابل بررسی نبود؛ در تنظیمات چک کنید.",
            actionLabel = "فعال‌سازی"
        )
        val batteryItem = evaluatePermission(
            id = ReadinessItemId.BATTERY_UNRESTRICTED,
            titleFa = "باتری بدون محدودیت",
            granted = batteryUnrestricted,
            readyDetail = "اپ از بهینه‌سازی باتری معاف است.",
            missingDetail = "محدودیت باتری فعال است؛ ممکن است گوشی در خواب اپ را ببندد.",
            unknownDetail = "وضعیت بهینه‌سازی باتری قابل بررسی نبود؛ تنظیمات را ببینید.",
            actionLabel = "تنظیم باتری"
        )
        val notificationsItem = evaluatePermission(
            id = ReadinessItemId.NOTIFICATIONS,
            titleFa = "اعلان‌ها",
            granted = notificationsGranted,
            readyDetail = "نمایش اعلان آلارم و نوار وضعیت فعال است.",
            missingDetail = "اعلان‌ها خاموش است؛ آلارم تمام‌صفحه و هشدارها نمایش داده نمی‌شوند.",
            unknownDetail = "وضعیت مجوز اعلان قابل بررسی نبود؛ آن را بررسی کنید.",
            actionLabel = "فعال‌سازی"
        )

        return BedtimeReadinessReport(
            items = listOf(
                loginItem,
                exactAlarmItem,
                fullScreenItem,
                batteryItem,
                notificationsItem
            )
        )
    }

    private fun evaluateLogin(
        hasCredentials: Boolean,
        loginCheckState: LmsLoginCheckState,
        loginVerifiedAtMillis: Long,
        nowMillis: Long
    ): ReadinessItem {
        if (!hasCredentials) {
            return ReadinessItem(
                id = ReadinessItemId.LMS_LOGIN,
                titleFa = "اعتبار لاگین LMS",
                status = ReadinessStatus.MISSING,
                detailFa = "هنوز وارد حساب دانشگاه نشده‌اید.",
                actionLabelFa = "ورود به LMS"
            )
        }
        return when (loginCheckState) {
            LmsLoginCheckState.FAILED -> ReadinessItem(
                id = ReadinessItemId.LMS_LOGIN,
                titleFa = "اعتبار لاگین LMS",
                status = ReadinessStatus.MISSING,
                detailFa = "آخرین ورود ناموفق بود یا نشست منقضی شده است.",
                actionLabelFa = "ورود مجدد"
            )
            LmsLoginCheckState.UNKNOWN -> ReadinessItem(
                id = ReadinessItemId.LMS_LOGIN,
                titleFa = "اعتبار لاگین LMS",
                status = ReadinessStatus.UNKNOWN,
                detailFa = "اعتبار لاگین هنوز تأیید نشده است؛ برای اطمینان برنامه را تازه‌سازی کنید.",
                actionLabelFa = "بررسی ورود"
            )
            LmsLoginCheckState.VERIFIED -> {
                val isFresh = loginVerifiedAtMillis > 0L &&
                    nowMillis >= loginVerifiedAtMillis &&
                    (nowMillis - loginVerifiedAtMillis) <= MAX_LOGIN_VERIFICATION_AGE_MILLIS
                if (isFresh) {
                    ReadinessItem(
                        id = ReadinessItemId.LMS_LOGIN,
                        titleFa = "اعتبار لاگین LMS",
                        status = ReadinessStatus.READY,
                        detailFa = "آخرین بررسی ورود در ساعت ${PersianTextUtils.formatTehranTime(loginVerifiedAtMillis)} موفق بوده است.",
                        actionLabelFa = "تازه‌سازی"
                    )
                } else {
                    ReadinessItem(
                        id = ReadinessItemId.LMS_LOGIN,
                        titleFa = "اعتبار لاگین LMS",
                        status = ReadinessStatus.UNKNOWN,
                        detailFa = "از آخرین تأیید ورود مدت زیادی گذشته است؛ پیش از خواب تازه‌سازی کنید.",
                        actionLabelFa = "بررسی ورود"
                    )
                }
            }
        }
    }

    private fun evaluatePermission(
        id: ReadinessItemId,
        titleFa: String,
        granted: Boolean?,
        readyDetail: String,
        missingDetail: String,
        unknownDetail: String,
        actionLabel: String
    ): ReadinessItem {
        return when (granted) {
            true -> ReadinessItem(
                id = id,
                titleFa = titleFa,
                status = ReadinessStatus.READY,
                detailFa = readyDetail,
                actionLabelFa = ""
            )
            false -> ReadinessItem(
                id = id,
                titleFa = titleFa,
                status = ReadinessStatus.MISSING,
                detailFa = missingDetail,
                actionLabelFa = actionLabel
            )
            null -> ReadinessItem(
                id = id,
                titleFa = titleFa,
                status = ReadinessStatus.UNKNOWN,
                detailFa = unknownDetail,
                actionLabelFa = "بررسی"
            )
        }
    }
}
