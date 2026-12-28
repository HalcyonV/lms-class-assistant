package com.example.session

import android.webkit.PermissionRequest
import com.example.domain.PersianTextUtils
import org.json.JSONObject

/**
 * WebView configuration constants and permission filters for BigBlueButton listen-only sessions.
 * Uses a modern desktop Chrome User-Agent so BBB does not reject Android WebView as unsupported,
 * while strictly blocking microphone, webcam, and screen capture permission requests.
 */
object BbbWebViewConfig {
    const val MIN_DESKTOP_CHROME_MAJOR: Int = 134
    const val MIN_MOBILE_CHROME_MAJOR: Int = MIN_DESKTOP_CHROME_MAJOR
    const val DESKTOP_CHROME_USER_AGENT: String =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$MIN_DESKTOP_CHROME_MAJOR.0.0.0 Safari/537.36"
    const val MOBILE_CHROME_USER_AGENT: String =
        "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$MIN_MOBILE_CHROME_MAJOR.0.0.0 Mobile Safari/537.36"
    const val USE_WIDE_VIEWPORT: Boolean = false
    const val LOAD_WITH_OVERVIEW_MODE: Boolean = false

    private val chromeMajorRegex = Regex("Chrome/(\\d+)\\.")
    private val sensitiveQueryRegex = Regex("([?&](?:sessionToken|token|auth|password|pass)=)[^&#\\s]+", RegexOption.IGNORE_CASE)

    /**
     * Produces a modern mobile Chrome User-Agent without Android WebView tokens (`; wv`, `Version/4.0`).
     * Reuses the WebView's real Chromium major version when >= [MIN_MOBILE_CHROME_MAJOR];
     * otherwise floors to Chrome 134 so BigBlueButton accepts the browser as modern mobile Chrome
     * and renders its responsive mobile layout without horizontal slide overflow.
     */
    fun buildModernMobileChromeUserAgent(defaultWebViewUa: String?): String {
        val major = resolveChromeMajor(defaultWebViewUa)
        return "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Mobile Safari/537.36"
    }

    /**
     * Produces a modern desktop Chrome User-Agent without Android WebView tokens (`; wv`, `Version/4.0`, `Mobile`).
     * Reuses the WebView's real Chromium major version when >= [MIN_DESKTOP_CHROME_MAJOR];
     * otherwise floors to Chrome 134 so BigBlueButton accepts the browser as modern desktop Chrome.
     */
    fun buildDesktopChromeUserAgent(defaultWebViewUa: String?): String {
        val major = resolveChromeMajor(defaultWebViewUa)
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    private fun resolveChromeMajor(defaultWebViewUa: String?): Int {
        val detectedMajor = chromeMajorRegex.find(defaultWebViewUa.orEmpty())
            ?.groupValues?.getOrNull(1)?.toIntOrNull()
        return if (detectedMajor != null && detectedMajor >= MIN_DESKTOP_CHROME_MAJOR) {
            detectedMajor
        } else {
            MIN_DESKTOP_CHROME_MAJOR
        }
    }

    /**
     * Redacts sensitive query parameters such as `sessionToken=...` before showing or logging URLs.
     */
    fun redactSensitiveUrl(rawUrl: String): String {
        if (rawUrl.isBlank()) return ""
        return sensitiveQueryRegex.replace(rawUrl) { match -> "${match.groupValues[1]}***" }
    }

    fun filterListenOnlySafeResources(requested: Array<String>?): Array<String> {
        if (requested.isNullOrEmpty()) return emptyArray()
        return requested.filter { resource ->
            resource == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
        }.toTypedArray()
    }
}

enum class SessionStepStatus {
    PENDING,
    IN_PROGRESS,
    DONE,
    FAILED,
    DISABLED
}

enum class QuickChipStatus {
    IDLE,
    SENDING,
    SENT,
    FAILED
}

data class BbbRoomInspection(
    val inMeeting: Boolean = false,
    val hasSlides: Boolean = false,
    val hasUsersList: Boolean = false,
    val audioState: String = "unknown", // connected_listen_only, modal_open, disconnected, unknown
    val chatInputVisible: Boolean = false,
    val chatToggleAvailable: Boolean = false,
    val usersToggleAvailable: Boolean = false,
    val bodyTextLen: Int = 0,
    val hasErrorText: Boolean = false,
    val errorSnippet: String = "",
    val readyState: String = "",
    val childCount: Int = 0,
    val hasAppRoot: Boolean = false,
    val hasBbbLoading: Boolean = false,
    val pageTitle: String = "",
    val visibleSnippet: String = "",
    val isWaitingForClass: Boolean = false,
    val hasMeetingEndedText: Boolean = false,
    val modalBlocking: Boolean = false,
    val sessionDetailsOpen: Boolean = false
) {
    companion object {
        fun fromJson(rawJson: String?): BbbRoomInspection {
            if (rawJson.isNullOrBlank()) return BbbRoomInspection()
            return runCatching {
                val obj = JSONObject(rawJson)
                BbbRoomInspection(
                    inMeeting = obj.optBoolean("inMeeting", false),
                    hasSlides = obj.optBoolean("hasSlides", false),
                    hasUsersList = obj.optBoolean("hasUsersList", false),
                    audioState = obj.optString("audioState", "unknown"),
                    chatInputVisible = obj.optBoolean("chatInputVisible", false),
                    chatToggleAvailable = obj.optBoolean("chatToggleAvailable", false),
                    usersToggleAvailable = obj.optBoolean("usersToggleAvailable", false),
                    bodyTextLen = obj.optInt("bodyTextLen", 0),
                    hasErrorText = obj.optBoolean("hasErrorText", false),
                    errorSnippet = obj.optString("errorSnippet", ""),
                    readyState = obj.optString("readyState", ""),
                    childCount = obj.optInt("childCount", 0),
                    hasAppRoot = obj.optBoolean("hasAppRoot", false),
                    hasBbbLoading = obj.optBoolean("hasBbbLoading", false),
                    pageTitle = obj.optString("pageTitle", ""),
                    visibleSnippet = obj.optString("visibleSnippet", ""),
                    isWaitingForClass = obj.optBoolean("isWaitingForClass", false),
                    hasMeetingEndedText = obj.optBoolean("hasMeetingEndedText", false),
                    modalBlocking = obj.optBoolean("modalBlocking", false),
                    sessionDetailsOpen = obj.optBoolean("sessionDetailsOpen", false)
                )
            }.getOrDefault(BbbRoomInspection())
        }
    }
}

/**
 * Plain, step-by-step Persian status model for the Session screen.
 * Eliminates vague permanent strings like «در انتظار پیوستن به صوت», «سلام: انتظار», «خسته نباشید: پایش».
 */
data class SessionUiProgress(
    val entryStatus: SessionStepStatus = SessionStepStatus.IN_PROGRESS,
    val entryLabel: String = "در حال ورود به کلاس...",
    val audioStatus: SessionStepStatus = SessionStepStatus.PENDING,
    val audioLabel: String = "در حال اتصال صوت...",
    val greetingStatus: SessionStepStatus = SessionStepStatus.PENDING,
    val greetingLabel: String = "سلام هنوز ارسال نشده",
    val closingStatus: SessionStepStatus = SessionStepStatus.PENDING,
    val closingLabel: String = "",
    val chatPanelOpen: Boolean = false,
    val hasVisibleMeetingContent: Boolean = false
) {
    companion object {
        fun buildEntryLabel(status: SessionStepStatus): String = when (status) {
            SessionStepStatus.PENDING -> "آماده ورود"
            SessionStepStatus.IN_PROGRESS -> "در حال ورود..."
            SessionStepStatus.DONE -> "وارد کلاس شدی"
            SessionStepStatus.FAILED -> "ورود ناموفق"
            SessionStepStatus.DISABLED -> "متوقف"
        }

        fun buildWaitingEntryLabel(startTimeMillis: Long): String {
            return if (startTimeMillis > 0L) {
                "منتظر شروع کلاس (ساعت ${PersianTextUtils.formatTehranTime(startTimeMillis)})"
            } else {
                "منتظر شروع کلاس"
            }
        }

        fun buildAudioLabel(status: SessionStepStatus, enabled: Boolean): String {
            if (!enabled) return "صوت دستی"
            return when (status) {
                SessionStepStatus.PENDING -> "آماده اتصال صوت"
                SessionStepStatus.IN_PROGRESS -> "در حال اتصال صوت..."
                SessionStepStatus.DONE -> "صوت وصل است (تنها شنونده)"
                SessionStepStatus.FAILED -> "صوت وصل نشد"
                SessionStepStatus.DISABLED -> "صوت دستی"
            }
        }

        fun buildGreetingLabel(status: SessionStepStatus, enabled: Boolean): String {
            if (!enabled) return "سلام خودکار خاموش"
            return when (status) {
                SessionStepStatus.PENDING -> "سلام پس از ورود"
                SessionStepStatus.IN_PROGRESS -> "در حال ارسال سلام..."
                SessionStepStatus.DONE -> "سلام ارسال شد"
                SessionStepStatus.FAILED -> "سلام ارسال نشد"
                SessionStepStatus.DISABLED -> "سلام خودکار خاموش"
            }
        }
    }
}
