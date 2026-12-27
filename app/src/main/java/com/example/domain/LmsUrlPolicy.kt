package com.example.domain

import java.net.URI
import java.util.Locale

/**
 * Enforces strict origin boundaries:
 * - Credentials may ONLY ever be submitted over HTTPS to the official University of Isfahan LMS host.
 * - BigBlueButton join links may ONLY be opened over HTTPS on *.ui.ac.ir or an explicitly configured host.
 * - Blocks http://, javascript:, file:, content:, data:, and foreign hosts.
 */
object LmsUrlPolicy {
    const val OFFICIAL_LMS_HOST = "lms3.ui.ac.ir"
    const val OFFICIAL_LMS_BASE_URL = "https://lms3.ui.ac.ir"
    const val OFFICIAL_DASHBOARD_URL = "https://lms3.ui.ac.ir/"
    const val OFFICIAL_CALENDAR_URL = "https://lms3.ui.ac.ir/pages/calendar/"
    const val OFFICIAL_NODEROOMS_URL = "https://lms3.ui.ac.ir/pages/noderooms"
    const val OFFICIAL_TEST_ROOM_URL = "https://lms3.ui.ac.ir/jaam/testroom"

    private val ALLOWED_BASE_DOMAIN = ".ui.ac.ir"

    private fun parseHttpsUri(rawUrl: String): URI? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        val uri = try {
            URI(trimmed)
        } catch (_: Exception) {
            return null
        }
        val scheme = uri.scheme?.lowercase(Locale.US) ?: return null
        if (scheme != "https") return null
        val host = uri.host?.lowercase(Locale.US) ?: return null
        if (host.isEmpty()) return null
        if (uri.userInfo != null) return null // Reject embedded userinfo@ tricks
        return uri
    }

    /**
     * Returns true ONLY if [rawUrl] is HTTPS targeting the exact official host `lms3.ui.ac.ir`.
     * User credentials must NEVER be sent to any URL failing this check.
     */
    fun isOfficialLmsCredentialUrl(rawUrl: String): Boolean {
        val uri = parseHttpsUri(rawUrl) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        return host == OFFICIAL_LMS_HOST && (uri.port == -1 || uri.port == 443)
    }

    /**
     * Returns true if [rawUrl] is a safe HTTPS class/calendar/BBB link under ui.ac.ir
     * or an optional user-configured BBB domain.
     */
    fun isAllowedSessionUrl(rawUrl: String, extraAllowedHost: String = ""): Boolean {
        val uri = parseHttpsUri(rawUrl) ?: return false
        val host = uri.host?.lowercase(Locale.US) ?: return false
        if (uri.port != -1 && uri.port != 443) return false
        if (host == OFFICIAL_LMS_HOST || host == "ui.ac.ir" || host.endsWith(ALLOWED_BASE_DOMAIN)) {
            return true
        }
        val extra = normalizeAllowedHost(extraAllowedHost)
        if (extra.isNotEmpty() && (host == extra || host.endsWith(".$extra"))) {
            return true
        }
        return false
    }

    fun normalizeAllowedHost(rawHost: String): String {
        val cleaned = rawHost.trim().lowercase(Locale.US)
            .removePrefix("https://")
            .removePrefix("http://")
            .substringBefore("/")
            .substringBefore(":")
            .trimStart('.')
        if (cleaned.isEmpty() || cleaned.contains(" ")) return ""
        if (!cleaned.matches(Regex("^[a-z0-9.-]+\\.[a-z]{2,}$"))) return ""
        return cleaned
    }

    /**
     * Resolves a possibly relative link against the official LMS calendar page safely.
     */
    fun resolveCalendarLink(href: String, extraAllowedHost: String = ""): String? {
        val raw = href.trim()
        if (raw.isEmpty()) return null
        val lower = raw.lowercase(Locale.US)
        if (lower.startsWith("javascript:") ||
            lower.startsWith("data:") ||
            lower.startsWith("file:") ||
            lower.startsWith("content:") ||
            lower.startsWith("vbscript:") ||
            lower == "#"
        ) {
            return null
        }
        val resolved = try {
            URI(OFFICIAL_CALENDAR_URL).resolve(raw).toString()
        } catch (_: Exception) {
            return null
        }
        return if (isAllowedSessionUrl(resolved, extraAllowedHost)) resolved else null
    }

    /**
     * Detects LMS/server 404 pages (e.g. «صفحه مورد نظر یافت نشد») so the session screen
     * reports an honest error instead of pretending to be connected.
     */
    fun looksLikeNotFoundText(pageText: String): Boolean {
        val norm = PersianTextUtils.normalizePersianForMatch(pageText)
        if (norm.isBlank()) return false
        val markers = listOf(
            "صفحه مورد نظر یافت نشد",
            "صفحه یافت نشد",
            "page not found",
            "404 not found",
            "error 404"
        )
        return markers.any { norm.contains(PersianTextUtils.normalizePersianForMatch(it)) }
    }
}
