package com.example.domain

enum class LogFilter(val labelFa: String) {
    ALL("همه"),
    SESSION("جلسه"),
    MESSAGE("پیام"),
    SCHEDULE("زمان‌بندی"),
    ERROR("خطا")
}

/**
 * Pure filtering and redaction utilities for the Logs screen.
 * Strictly strips or masks passwords, cookies, session tokens, and auth headers
 * even when embedded inside free-form log lines.
 */
object SafeLogSanitizer {
    private val urlParamSecretRegex = Regex(
        "([?&](?:sessionToken|token|access_token|refresh_token|id_token|auth|authorization|password|pass|pwd|sesskey|cookie|phpsessid|moodlesession|jsessionid|api_key|apikey)=)[^&#\\s\"']+",
        RegexOption.IGNORE_CASE
    )
    private val bearerHeaderRegex = Regex(
        "\\b((?:Authorization|Proxy-Authorization|X-Auth-Token|X-API-Key)\\s*[:=]\\s*)[^\\r\\n,;]+",
        RegexOption.IGNORE_CASE
    )
    private val authSchemeRegex = Regex(
        "\\b((?:Bearer|Basic)\\s+)[A-Za-z0-9._~+/=-]+",
        RegexOption.IGNORE_CASE
    )
    private val cookieHeaderRegex = Regex(
        "\\b((?:Set-)?Cookie\\s*[:=]\\s*)[^\\r\\n\"]+",
        RegexOption.IGNORE_CASE
    )
    private val jsonSecretRegex = Regex(
        "(\"(?:password|pass|pwd|sessionToken|token|access_token|refresh_token|id_token|auth|authorization|cookie|set-cookie|sesskey|api_key|apikey|secret)\"\\s*:\\s*\")[^\"]*(\")",
        RegexOption.IGNORE_CASE
    )
    private val keyValueSecretRegex = Regex(
        "(?<![A-Za-z0-9_])((?:password|pass|pwd|sessionToken|session_token|access_token|refresh_token|id_token|auth_token|token|sesskey|moodleSession|phpsessid|jsessionid|lms_session|session_id|api_key|apikey|secret|رمز\\s*عبور|رمز)\\s*[:=]\\s*)[^\\s,;\"'&)]+",
        RegexOption.IGNORE_CASE
    )

    fun filterLogs(logs: List<ActivityLogEntry>, filter: LogFilter): List<ActivityLogEntry> {
        val realLogs = logs.filterNot { it.isDryRun || it.category == LogCategory.DRY_RUN }
        return when (filter) {
            LogFilter.ALL -> realLogs
            LogFilter.SESSION -> realLogs.filter { it.category == LogCategory.SESSION }
            LogFilter.MESSAGE -> realLogs.filter { it.category == LogCategory.MESSAGE }
            LogFilter.SCHEDULE -> realLogs.filter { it.category == LogCategory.SCHEDULE }
            LogFilter.ERROR -> realLogs.filter { it.category == LogCategory.ERROR }
        }
    }

    fun sanitize(raw: String): String {
        if (raw.isEmpty()) return ""
        var out = raw
        out = urlParamSecretRegex.replace(out) { "${it.groupValues[1]}***" }
        out = jsonSecretRegex.replace(out) { "${it.groupValues[1]}***${it.groupValues[2]}" }
        out = cookieHeaderRegex.replace(out) { "${it.groupValues[1]}***" }
        out = bearerHeaderRegex.replace(out) { "${it.groupValues[1]}***" }
        out = authSchemeRegex.replace(out) { "${it.groupValues[1]}***" }
        out = keyValueSecretRegex.replace(out) { "${it.groupValues[1]}***" }
        return out
    }

    fun buildSafeCopyableLogsText(
        logs: List<ActivityLogEntry>,
        filter: LogFilter,
        diagnosticText: String? = null
    ): String {
        val filtered = filterLogs(logs, filter)
        val raw = buildString {
            appendLine("گزارش امن دستیار کلاس LMS (فیلتر: ${filter.labelFa})")
            if (!diagnosticText.isNullOrBlank()) {
                appendLine("---")
                appendLine(diagnosticText.trim())
            }
            appendLine("---")
            if (filtered.isEmpty()) {
                appendLine("رویدادی در این فیلتر ثبت نشده است.")
            } else {
                filtered.forEach { entry ->
                    val time = PersianTextUtils.formatTehranTime(entry.timestampMillis)
                    val titlePart = entry.classTitle?.takeIf { it.isNotBlank() }?.let { " | $it" }.orEmpty()
                    appendLine("[$time] [${entry.category.labelFa}]$titlePart: ${entry.message}")
                }
            }
        }.trim()
        return sanitize(raw)
    }
}
