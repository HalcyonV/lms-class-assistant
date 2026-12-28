package com.example.network

import android.webkit.CookieManager
import com.example.domain.CalendarParseDiagnostics
import com.example.domain.CalendarParseResult
import com.example.domain.CalendarParserConfig
import com.example.domain.ClassSession
import com.example.domain.LmsCalendarParser
import com.example.domain.LmsNodeRoomsParser
import com.example.domain.LmsScheduleMerger
import com.example.domain.LmsUrlPolicy
import com.example.domain.NodeRoomsParseResult
import com.example.domain.PersianTextUtils
import com.example.domain.ServerClock
import com.example.domain.TwoSourceMergeResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.IOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.security.cert.CertPathValidatorException
import java.security.cert.CertificateException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException

sealed class LmsSyncResult {
    data class Success(
        val sessions: List<ClassSession>,
        val strategyUsed: String,
        val loggedInAutomatically: Boolean = false,
        val emptyDaysFound: Int = 0,
        val dayHeadersFound: Int = 0,
        val loggedInUserName: String? = null,
        val diagnostics: CalendarParseDiagnostics = CalendarParseDiagnostics(
            dayHeadersCount = dayHeadersFound,
            emptyDaysCount = emptyDaysFound
        )
    ) : LmsSyncResult()

    data class AuthError(
        val stepFa: String,
        val messageFa: String,
        val diagnosticSummary: String = ""
    ) : LmsSyncResult()

    data class NeedsInteractiveLogin(
        val stepFa: String,
        val messageFa: String,
        val diagnosticSummary: String = ""
    ) : LmsSyncResult()

    data class NetworkError(
        val stepFa: String,
        val messageFa: String,
        val diagnosticSummary: String = "",
        val isSslError: Boolean = false
    ) : LmsSyncResult()

    data class ParseError(
        val stepFa: String,
        val messageFa: String,
        val diagnosticSummary: String,
        val diagnostics: CalendarParseDiagnostics = CalendarParseDiagnostics(),
        val loggedInAutomatically: Boolean = false,
        val loggedInUserName: String? = null,
        val hasNonEmptyDays: Boolean = false
    ) : LmsSyncResult()
}

sealed class WebViewSessionPrepResult {
    data class Ready(val userDisplayName: String? = null) : WebViewSessionPrepResult()
    data class Failed(
        val reasonFa: String,
        val isSslError: Boolean = false
    ) : WebViewSessionPrepResult()
}

/**
 * In-memory CookieJar strictly scoped to https://lms3.ui.ac.ir.
 * Also supports syncing fresh session cookies into Android WebView's CookieManager
 * so /jaam/joinfuture/<hex> redirects work immediately inside SessionActivity.
 */
internal class OfficialLmsCookieJar(
    private val serverClock: ServerClock = ServerClock()
) : CookieJar {
    private val store = LinkedHashMap<String, MutableList<Cookie>>()
    private val lock = Any()

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        if (!url.isHttps || url.host.lowercase() != LmsUrlPolicy.OFFICIAL_LMS_HOST) return
        synchronized(lock) {
            val existing = store.getOrPut(url.host) { mutableListOf() }
            for (cookie in cookies) {
                existing.removeAll { it.name == cookie.name && it.path == cookie.path }
                existing.add(cookie)
            }
        }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        if (!url.isHttps || url.host.lowercase() != LmsUrlPolicy.OFFICIAL_LMS_HOST) return emptyList()
        synchronized(lock) {
            val now = serverClock.adjustedNowMillis()
            val list = store[url.host] ?: return emptyList()
            list.removeAll { it.expiresAt < now }
            return list.toList()
        }
    }

    fun getAllOfficialCookies(): List<Cookie> = synchronized(lock) {
        val now = serverClock.adjustedNowMillis()
        val list = store[LmsUrlPolicy.OFFICIAL_LMS_HOST] ?: return emptyList()
        list.removeAll { it.expiresAt < now }
        list.toList()
    }

    fun clear() = synchronized(lock) {
        store.clear()
    }
}

/**
 * Official University of Isfahan LMS HTTPS client.
 * Confirmed real-world flow:
 * 1) /pages/calendar/ opens even when logged out (showing no events), so we must authenticate via dashboard https://lms3.ui.ac.ir/ first!
 * 2) Cookies are session-only, so every sync checks authentication and re-logs in automatically when needed.
 * 3) Fresh cookies are mirrored into WebView CookieManager so /jaam/joinfuture/<hex> links redirect into BigBlueButton.
 */
class LmsSessionClient(
    val sessionMutex: Mutex = Mutex(),
    val serverClock: ServerClock = ServerClock(),
    var onServerClockUpdated: ((Long) -> Unit)? = null
) {

    private val cookieJar = OfficialLmsCookieJar(serverClock)

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .cookieJar(cookieJar)
        .followRedirects(true)
        .followSslRedirects(false)
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .addInterceptor { chain ->
            val req = chain.request()
            if (!req.url.isHttps) {
                throw IOException("اتصال غیرامن مسدود شد (فقط HTTPS مجاز است).")
            }
            val updated = req.newBuilder()
                .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/126.0 Mobile Safari/537.36")
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8")
                .header("Accept-Language", "fa-IR,fa;q=0.9,en;q=0.5")
                .build()
            val response = chain.proceed(updated)
            if (req.url.host.equals(LmsUrlPolicy.OFFICIAL_LMS_HOST, ignoreCase = true)) {
                val dateHeader = response.header("Date")
                if (serverClock.updateFromDateHeader(dateHeader)) {
                    onServerClockUpdated?.invoke(serverClock.currentOffsetMillis())
                }
            }
            response
        }
        .addNetworkInterceptor { chain ->
            val req = chain.request()
            validateRedirectHopUrl(req.url.toString())
            chain.proceed(req)
        }
        .build()

    fun clearSessionCookies() {
        cookieJar.clear()
        try {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
        } catch (_: Exception) {
            // Safe ignore in non-WebView JVM tests
        }
    }

    /**
     * Clears session cookies under the shared [sessionMutex] so cookies are never wiped
     * mid-sync or mid-session-entry.
     */
    suspend fun clearSessionCookiesSafely() = sessionMutex.withLock {
        clearSessionCookies()
    }

    /**
     * Runs an arbitrary session/cookie-sensitive operation under the shared [sessionMutex].
     */
    internal suspend fun <T> withSessionLock(block: suspend () -> T): T = sessionMutex.withLock {
        block()
    }

    /**
     * Performs a lightweight HTTPS HEAD request to the official LMS host strictly to refresh
     * [serverClock] from the HTTP `Date` response header (e.g. after WebView login completes).
     * Never throws; returns true when a valid `Date` header was received.
     */
    fun syncServerClockFromServer(url: String = LmsUrlPolicy.OFFICIAL_DASHBOARD_URL): Boolean {
        if (!LmsUrlPolicy.isOfficialLmsCredentialUrl(url)) return false
        val beforeSyncedAt = serverClock.lastSyncedAtDeviceMillis()
        return try {
            val req = Request.Builder().url(url).head().build()
            httpClient.newCall(req).execute().use { resp ->
                // The OkHttp interceptor already parses Date and notifies onServerClockUpdated.
                serverClock.lastSyncedAtDeviceMillis() > beforeSyncedAt || !resp.header("Date").isNullOrBlank()
            }
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Fetches the calendar page safely:
     * - Serialized via [sessionMutex] with session entry and cookie clearing.
     * - Tries existing WebView cookies first if requested.
     * - If logged out / empty calendar shell, ALWAYS performs login via dashboard https://lms3.ui.ac.ir/
     *   and re-fetches /pages/calendar/ with the fresh session.
     */
    enum class PartialFailureKind {
        SSL,
        SESSION_EXPIRED,
        AUTH,
        TRANSIENT_NETWORK,
        PARSE_OR_PARTIAL
    }

    companion object {
        const val SSL_ERROR_MESSAGE_FA =
            "اتصال امن به سرور کلاس برقرار نشد. اگر VPN یا پروکسی روشن است آن را خاموش کنید و تاریخ گوشی را بررسی کنید"
        const val SOCKET_ERROR_MESSAGE_FA =
            "ارتباط شبکه با سرور قطع شد. اتصال اینترنت را بررسی کنید و دوباره تلاش کنید."
        const val GENERIC_NETWORK_ERROR_MESSAGE_FA =
            "ارتباط با سرور کلاس برقرار نشد. اتصال اینترنت را بررسی کنید."
        const val GENERIC_UNEXPECTED_ERROR_MESSAGE_FA =
            "خطای غیرمنتظره در ارتباط با سرور رخ داد."

        /**
         * Enforces HTTPS and allowed ui.ac.ir host policy on every network request/redirect hop.
         * Throws [IOException] for HTTP downgrades or redirects to unrelated external hosts.
         */
        fun validateRedirectHopUrl(hopUrl: String, extraAllowedHost: String = "") {
            if (!hopUrl.startsWith("https://", ignoreCase = true)) {
                throw IOException("اتصال غیرامن یا دانگرید HTTP مسدود شد (فقط HTTPS مجاز است).")
            }
            if (!LmsUrlPolicy.isAllowedSessionUrl(hopUrl, extraAllowedHost)) {
                throw IOException("هدایت به دامنه خارج از ui.ac.ir مسدود شد.")
            }
        }

        /**
         * Returns true if [error] or any cause in its chain represents a TLS/SSL or
         * certificate validation failure.
         */
        fun isSslThrowable(error: Throwable?): Boolean {
            var current = error
            val visited = HashSet<Throwable>()
            while (current != null && visited.add(current)) {
                if (current is SSLException ||
                    current is CertPathValidatorException ||
                    current is CertificateException
                ) {
                    return true
                }
                current = current.cause
            }
            return false
        }

        fun buildTechnicalSummary(error: Throwable): String {
            val parts = mutableListOf<String>()
            var current: Throwable? = error
            val visited = HashSet<Throwable>()
            while (current != null && visited.add(current) && parts.size < 3) {
                val label = current.javaClass.simpleName
                val msg = current.message?.trim().orEmpty()
                parts.add(if (msg.isNotEmpty()) "$label: $msg" else label)
                current = current.cause
            }
            return parts.joinToString(" <- ").take(240)
        }

        /**
         * Maps a network or unexpected throwable into a clean user-facing [LmsSyncResult.NetworkError].
         * Technical Java/SSL details are placed strictly in [LmsSyncResult.NetworkError.diagnosticSummary].
         */
        fun mapNetworkException(stepFa: String, error: Throwable): LmsSyncResult.NetworkError {
            return when {
                error is SSLException || isSslThrowable(error) -> LmsSyncResult.NetworkError(
                    stepFa = stepFa,
                    messageFa = SSL_ERROR_MESSAGE_FA,
                    diagnosticSummary = buildTechnicalSummary(error),
                    isSslError = true
                )
                error is UnknownHostException -> LmsSyncResult.NetworkError(
                    stepFa = stepFa,
                    messageFa = "دسترسی به سرور lms3.ui.ac.ir ممکن نیست. اتصال اینترنت یا VPN را بررسی کنید.",
                    diagnosticSummary = buildTechnicalSummary(error),
                    isSslError = false
                )
                error is SocketTimeoutException -> LmsSyncResult.NetworkError(
                    stepFa = stepFa,
                    messageFa = "زمان انتظار برای پاسخ سامانه LMS به پایان رسید.",
                    diagnosticSummary = buildTechnicalSummary(error),
                    isSslError = false
                )
                error is SocketException -> LmsSyncResult.NetworkError(
                    stepFa = stepFa,
                    messageFa = SOCKET_ERROR_MESSAGE_FA,
                    diagnosticSummary = buildTechnicalSummary(error),
                    isSslError = false
                )
                error is IOException -> LmsSyncResult.NetworkError(
                    stepFa = stepFa,
                    messageFa = GENERIC_NETWORK_ERROR_MESSAGE_FA,
                    diagnosticSummary = buildTechnicalSummary(error),
                    isSslError = false
                )
                else -> LmsSyncResult.NetworkError(
                    stepFa = stepFa,
                    messageFa = GENERIC_UNEXPECTED_ERROR_MESSAGE_FA,
                    diagnosticSummary = buildTechnicalSummary(error),
                    isSslError = false
                )
            }
        }

        /**
         * Formats a single concise log line with the stage name appearing EXACTLY once.
         * SSL errors log the exact simple SSL message rather than a generic network error prefix.
         */
        fun formatNetworkErrorLog(stepFa: String, messageFa: String, isSslError: Boolean): String {
            return if (isSslError) {
                "مرحله «$stepFa»: $messageFa"
            } else {
                "خطای شبکه در مرحله «$stepFa»: $messageFa"
            }
        }

        fun isSslErrorReason(reasonFa: String): Boolean = reasonFa == SSL_ERROR_MESSAGE_FA

        fun classifyPartialFailure(failure: TwoSourceMergeResult.PartialFailure): PartialFailureKind {
            val diag = failure.diagnosticSummary
            return when {
                isSslErrorReason(failure.reasonFa) -> PartialFailureKind.SSL
                failure.isSessionExpired -> PartialFailureKind.SESSION_EXPIRED
                failure.failedSourceFa == "لاگین" -> PartialFailureKind.AUTH
                failure.failedSourceFa == "دریافت صفحات" ||
                    diag.contains("IOException", ignoreCase = true) ||
                    diag.contains("SocketException", ignoreCase = true) ||
                    diag.contains("SocketTimeoutException", ignoreCase = true) ||
                    diag.contains("UnknownHostException", ignoreCase = true) ||
                    diag.contains("ConnectException", ignoreCase = true) ||
                    diag.contains("HTTP ") -> PartialFailureKind.TRANSIENT_NETWORK
                else -> PartialFailureKind.PARSE_OR_PARTIAL
            }
        }

        /**
         * Allows at most one automatic retry for transient non-SSL errors only.
         * SSL/certificate failures never auto-retry (manual retry button remains available).
         */
        fun shouldAutoRetry(firstAttempt: LmsSyncResult): Boolean =
            (firstAttempt is LmsSyncResult.NetworkError && !firstAttempt.isSslError) ||
                firstAttempt is LmsSyncResult.NeedsInteractiveLogin ||
                firstAttempt is LmsSyncResult.ParseError
    }

    suspend fun fetchAndParseCalendar(
        username: String?,
        password: String?,
        parserConfig: CalendarParserConfig,
        extraBbbHost: String,
        useWebViewCookiesFirst: Boolean = true
    ): LmsSyncResult = fetchAndParseCalendarWith(
        hasCredentials = !username.isNullOrBlank() && !password.isNullOrEmpty()
    ) { attemptUseWebViewCookies ->
        fetchAndParseCalendarOnce(
            username = username,
            password = password,
            parserConfig = parserConfig,
            extraBbbHost = extraBbbHost,
            useWebViewCookiesFirst = if (attemptUseWebViewCookies) useWebViewCookiesFirst else false
        )
    }

    internal suspend fun fetchAndParseCalendarWith(
        hasCredentials: Boolean,
        runAttempt: suspend (useWebViewCookiesFirst: Boolean) -> LmsSyncResult
    ): LmsSyncResult = sessionMutex.withLock {
        withContext(Dispatchers.IO) {
            val firstAttempt = runAttempt(true)
            if (firstAttempt is LmsSyncResult.Success) {
                return@withContext firstAttempt
            }
            if (!hasCredentials || !shouldAutoRetry(firstAttempt)) {
                return@withContext firstAttempt
            }
            val retryAttempt = runAttempt(false)
            if (retryAttempt is LmsSyncResult.Success) {
                return@withContext retryAttempt
            }
            return@withContext when (retryAttempt) {
                is LmsSyncResult.AuthError -> retryAttempt.copy(
                    diagnosticSummary = listOf(retryAttempt.diagnosticSummary, "پس از ۱ تلاش مجدد خودکار").filter { it.isNotBlank() }.joinToString(" | ")
                )
                is LmsSyncResult.NeedsInteractiveLogin -> retryAttempt.copy(
                    diagnosticSummary = listOf(retryAttempt.diagnosticSummary, "پس از ۱ تلاش مجدد خودکار").filter { it.isNotBlank() }.joinToString(" | ")
                )
                is LmsSyncResult.NetworkError -> retryAttempt.copy(
                    diagnosticSummary = listOf(retryAttempt.diagnosticSummary, "پس از ۱ تلاش مجدد خودکار").filter { it.isNotBlank() }.joinToString(" | ")
                )
                is LmsSyncResult.ParseError -> retryAttempt.copy(
                    diagnosticSummary = listOf(retryAttempt.diagnosticSummary, "پس از ۱ تلاش مجدد خودکار").filter { it.isNotBlank() }.joinToString(" | ")
                )
                is LmsSyncResult.Success -> retryAttempt
            }
        }
    }

    private fun fetchAndParseCalendarOnce(
        username: String?,
        password: String?,
        parserConfig: CalendarParserConfig,
        extraBbbHost: String,
        useWebViewCookiesFirst: Boolean
    ): LmsSyncResult {
        var currentStep = "تقویم"
        return try {
            val parser = LmsCalendarParser(config = parserConfig, extraAllowedHost = extraBbbHost)
            val webViewCookieHeader = if (useWebViewCookiesFirst) readWebViewCookies() else null

            // Step 1: If WebView cookies exist, try reading calendar right away
            if (!webViewCookieHeader.isNullOrBlank()) {
                currentStep = "خواندن تقویم با نشست فعال مرورگر"
                val calResp = httpGet(LmsUrlPolicy.OFFICIAL_CALENDAR_URL, webViewCookieHeader)
                if (calResp.code !in 200..399) {
                    if (username.isNullOrBlank() || password.isNullOrEmpty()) {
                        return LmsSyncResult.NetworkError(
                            stepFa = currentStep,
                            messageFa = "دریافت تقویم با نشست فعال با خطای HTTP ${calResp.code} مواجه شد.",
                            diagnosticSummary = "نشانی نهایی: ${calResp.finalUrl}"
                        )
                    }
                    // Otherwise fall through to fresh dashboard login below
                } else when (val firstParse = parser.parse(calResp.body)) {
                    is CalendarParseResult.Success -> {
                        return LmsSyncResult.Success(
                            sessions = firstParse.sessions,
                            strategyUsed = "${firstParse.strategyUsed} (نشست WebView)",
                            loggedInAutomatically = false,
                            emptyDaysFound = firstParse.emptyDaysFound,
                            dayHeadersFound = firstParse.dayHeadersFound,
                            loggedInUserName = firstParse.userDisplayName,
                            diagnostics = firstParse.diagnostics
                        )
                    }
                    is CalendarParseResult.SessionExpired -> {
                        // Expected for session-only cookies — proceed to fresh dashboard login!
                    }
                    is CalendarParseResult.ParseError -> {
                        // If we have stored credentials, try a fresh login before giving up
                        if (username.isNullOrBlank() || password.isNullOrEmpty()) {
                            return LmsSyncResult.ParseError(
                                stepFa = currentStep,
                                messageFa = firstParse.messageFa,
                                diagnosticSummary = "${firstParse.diagnosticSummary} | HTTP ${calResp.code}",
                                diagnostics = firstParse.diagnostics,
                                loggedInAutomatically = false,
                                loggedInUserName = firstParse.userDisplayName,
                                hasNonEmptyDays = firstParse.hasNonEmptyDays
                            )
                        }
                    }
                }
            }

    // Step 2: Require credentials to login at dashboard https://lms3.ui.ac.ir/
    if (username.isNullOrBlank() || password.isNullOrEmpty()) {
        return LmsSyncResult.AuthError(
            stepFa = "لاگین",
            messageFa = "نشست فعال نیست و نام کاربری/رمز عبور ذخیره نشده است. لطفاً ابتدا وارد سامانه LMS شوید.",
            diagnosticSummary = "برای دریافت تقویم ابتدا باید از داشبورد https://lms3.ui.ac.ir/ لاگین کنید."
        )
    }

    // Clear stale cookies before fresh session login (never assume previous session is alive)
    cookieJar.clear()

    currentStep = "لاگین (داشبورد https://lms3.ui.ac.ir/)"
    val loginResult = loginViaDashboard(username, password) { step -> currentStep = step }
    when (loginResult) {
        is LoginOutcome.Success -> {
            // Mirror authenticated session cookies into WebView so joinfuture links work
            syncCookiesToWebView()

            currentStep = "تقویم (https://lms3.ui.ac.ir/pages/calendar/)"
            val refreshedResp = httpGet(LmsUrlPolicy.OFFICIAL_CALENDAR_URL, extraCookieHeader = null)
            if (refreshedResp.code !in 200..399) {
                return LmsSyncResult.NetworkError(
                    stepFa = currentStep,
                    messageFa = "دریافت تقویم با خطای HTTP ${refreshedResp.code} مواجه شد.",
                    diagnosticSummary = "نشانی نهایی: ${refreshedResp.finalUrl}"
                )
            }

            currentStep = "تقویم (تحلیل HTML)"
            return when (val secondParse = parser.parse(refreshedResp.body)) {
                is CalendarParseResult.Success -> {
                    LmsSyncResult.Success(
                        sessions = secondParse.sessions,
                        strategyUsed = secondParse.strategyUsed,
                        loggedInAutomatically = true,
                        emptyDaysFound = secondParse.emptyDaysFound,
                        dayHeadersFound = secondParse.dayHeadersFound,
                        loggedInUserName = secondParse.userDisplayName ?: loginResult.userDisplayName,
                        diagnostics = secondParse.diagnostics
                    )
                }
                is CalendarParseResult.SessionExpired -> {
                    LmsSyncResult.NeedsInteractiveLogin(
                        stepFa = currentStep,
                        messageFa = "ورود انجام شد اما صفحه تقویم هنوز نشست فعال را تشخیص نداد. لطفاً با «ورود دستی (WebView)» وارد شوید تا برنامه مستقیماً از همان نشست خوانده شود.",
                        diagnosticSummary = "${secondParse.reasonFa} | HTTP ${refreshedResp.code} | طول صفحه: ${refreshedResp.body.length}"
                    )
                }
                is CalendarParseResult.ParseError -> {
                    LmsSyncResult.ParseError(
                        stepFa = currentStep,
                        messageFa = secondParse.messageFa,
                        diagnosticSummary = "${secondParse.diagnosticSummary} | HTTP ${refreshedResp.code} | طول صفحه: ${refreshedResp.body.length}",
                        diagnostics = secondParse.diagnostics,
                        loggedInAutomatically = true,
                        loggedInUserName = secondParse.userDisplayName ?: loginResult.userDisplayName,
                        hasNonEmptyDays = secondParse.hasNonEmptyDays
                    )
                }
            }
        }
        is LoginOutcome.NeedsInteractive -> {
            LmsSyncResult.NeedsInteractiveLogin(
                stepFa = loginResult.stepFa,
                messageFa = loginResult.reasonFa,
                diagnosticSummary = loginResult.diagnostics
            )
        }
        is LoginOutcome.Failure -> {
            LmsSyncResult.AuthError(
                stepFa = loginResult.stepFa,
                messageFa = loginResult.reasonFa,
                diagnosticSummary = loginResult.diagnostics
            )
        }
    }
} catch (e: CancellationException) {
    throw e
} catch (e: SSLException) {
    mapNetworkException(currentStep, e)
} catch (e: UnknownHostException) {
    mapNetworkException(currentStep, e)
} catch (e: SocketTimeoutException) {
    mapNetworkException(currentStep, e)
} catch (e: IOException) {
    mapNetworkException(currentStep, e)
} catch (e: Exception) {
    mapNetworkException(currentStep, e)
}
    }

    /**
     * Fetches and merges BOTH official LMS sources (Today/Calendar + noderooms) safely
     * under [sessionMutex]. Partial failure in either page returns [TwoSourceMergeResult.PartialFailure]
     * so cached sessions are never wiped.
     */
    internal class LoginFlowException(
        val reasonFa: String,
        val diagnostics: String = "",
        val isNeedsInteractive: Boolean = false
    ) : Exception(reasonFa)

    internal fun isSessionExpiredHtml(
        calendarBody: String?,
        nodeRoomsBody: String?,
        parserConfig: CalendarParserConfig = CalendarParserConfig(),
        extraBbbHost: String = ""
    ): Boolean {
        val calExpired = calendarBody != null &&
            LmsCalendarParser(config = parserConfig, extraAllowedHost = extraBbbHost)
                .parse(calendarBody) is CalendarParseResult.SessionExpired
        val nrExpired = nodeRoomsBody != null &&
            LmsNodeRoomsParser(extraAllowedHost = extraBbbHost)
                .parse(nodeRoomsBody) is NodeRoomsParseResult.SessionExpired
        return calExpired || nrExpired
    }

    internal suspend fun executeMergedScheduleFetch(
        username: String?,
        password: String?,
        parserConfig: CalendarParserConfig = CalendarParserConfig(),
        extraBbbHost: String = "",
        useWebViewCookiesFirst: Boolean = true,
        readCookies: () -> String? = { readWebViewCookies() },
        clearCookies: () -> Unit = { cookieJar.clear() },
        syncCookies: () -> Unit = { syncCookiesToWebView() },
        performLogin: (String, String) -> LoginOutcome = { u, p -> loginViaDashboard(u, p) {} },
        performGet: (String, String?) -> HttpResponseSnapshot = { url, header -> httpGet(url, header) }
    ): TwoSourceMergeResult = fetchAndParseMergedScheduleWith(
        parserConfig = parserConfig,
        extraBbbHost = extraBbbHost,
        fetchPages = {
            val webViewCookieHeader = if (useWebViewCookiesFirst) readCookies() else null
            val hasCreds = !username.isNullOrBlank() && !password.isNullOrEmpty()
            var loggedInFresh = false

            if (webViewCookieHeader.isNullOrBlank() && hasCreds) {
                clearCookies()
                when (val outcome = performLogin(username, password)) {
                    is LoginOutcome.Success -> {
                        syncCookies()
                        loggedInFresh = true
                    }
                    is LoginOutcome.NeedsInteractive -> throw LoginFlowException(
                        reasonFa = outcome.reasonFa,
                        diagnostics = outcome.diagnostics,
                        isNeedsInteractive = true
                    )
                    is LoginOutcome.Failure -> throw LoginFlowException(
                        reasonFa = outcome.reasonFa,
                        diagnostics = outcome.diagnostics,
                        isNeedsInteractive = false
                    )
                }
            }

            val effectiveCookie = if (loggedInFresh) null else webViewCookieHeader
            val calResp = performGet(LmsUrlPolicy.OFFICIAL_CALENDAR_URL, effectiveCookie)
            val nrResp = performGet(LmsUrlPolicy.OFFICIAL_NODEROOMS_URL, effectiveCookie)
            val httpFailed = calResp.code !in 200..399 || nrResp.code !in 200..399
            val sessionExpired200 = !httpFailed && isSessionExpiredHtml(
                calendarBody = calResp.body,
                nodeRoomsBody = nrResp.body,
                parserConfig = parserConfig,
                extraBbbHost = extraBbbHost
            )
            if ((httpFailed || sessionExpired200) && hasCreds && !loggedInFresh) {
                clearCookies()
                when (val outcome = performLogin(username, password)) {
                    is LoginOutcome.Success -> {
                        syncCookies()
                        val retryCal = performGet(LmsUrlPolicy.OFFICIAL_CALENDAR_URL, null)
                        val retryNr = performGet(LmsUrlPolicy.OFFICIAL_NODEROOMS_URL, null)
                        Pair(
                            if (retryCal.code in 200..399) Result.success(retryCal.body)
                            else Result.failure(IOException("HTTP ${retryCal.code}")),
                            if (retryNr.code in 200..399) Result.success(retryNr.body)
                            else Result.failure(IOException("HTTP ${retryNr.code}"))
                        )
                    }
                    is LoginOutcome.NeedsInteractive -> Pair(
                        Result.failure(
                            LoginFlowException(
                                reasonFa = outcome.reasonFa,
                                diagnostics = outcome.diagnostics,
                                isNeedsInteractive = true
                            )
                        ),
                        Result.failure(
                            LoginFlowException(
                                reasonFa = outcome.reasonFa,
                                diagnostics = outcome.diagnostics,
                                isNeedsInteractive = true
                            )
                        )
                    )
                    is LoginOutcome.Failure -> Pair(
                        Result.failure(
                            LoginFlowException(
                                reasonFa = outcome.reasonFa,
                                diagnostics = outcome.diagnostics,
                                isNeedsInteractive = false
                            )
                        ),
                        Result.failure(
                            LoginFlowException(
                                reasonFa = outcome.reasonFa,
                                diagnostics = outcome.diagnostics,
                                isNeedsInteractive = false
                            )
                        )
                    )
                }
            } else {
                Pair(
                    if (calResp.code in 200..399) Result.success(calResp.body)
                    else Result.failure(IOException("HTTP ${calResp.code}")),
                    if (nrResp.code in 200..399) Result.success(nrResp.body)
                    else Result.failure(IOException("HTTP ${nrResp.code}"))
                )
            }
        }
    )

    suspend fun fetchAndParseMergedSchedule(
        username: String?,
        password: String?,
        parserConfig: CalendarParserConfig,
        extraBbbHost: String,
        useWebViewCookiesFirst: Boolean = true
    ): TwoSourceMergeResult = executeMergedScheduleFetch(
        username = username,
        password = password,
        parserConfig = parserConfig,
        extraBbbHost = extraBbbHost,
        useWebViewCookiesFirst = useWebViewCookiesFirst
    )

    /**
     * Core two-source sync engine serialized via [sessionMutex].
     * Always rethrows [CancellationException] and never produces partial success.
     */
    internal suspend fun fetchAndParseMergedScheduleWith(
        parserConfig: CalendarParserConfig = CalendarParserConfig(),
        extraBbbHost: String = "",
        fetchPages: suspend () -> Pair<Result<String>, Result<String>>
    ): TwoSourceMergeResult = sessionMutex.withLock {
        withContext(Dispatchers.IO) {
            val (calendarHtmlResult, nodeRoomsHtmlResult) = try {
                fetchPages()
            } catch (e: CancellationException) {
                throw e
            } catch (e: LoginFlowException) {
                return@withContext TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "لاگین",
                    reasonFa = e.reasonFa,
                    isSessionExpired = e.isNeedsInteractive,
                    diagnosticSummary = e.diagnostics
                )
            } catch (e: SSLException) {
                return@withContext TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "دریافت صفحات",
                    reasonFa = SSL_ERROR_MESSAGE_FA,
                    diagnosticSummary = buildTechnicalSummary(e)
                )
            } catch (e: IOException) {
                val mapped = mapNetworkException("دریافت صفحات", e)
                return@withContext TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "دریافت صفحات",
                    reasonFa = mapped.messageFa,
                    diagnosticSummary = mapped.diagnosticSummary
                )
            } catch (e: Exception) {
                val mapped = mapNetworkException("دریافت صفحات", e)
                return@withContext TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "دریافت صفحات",
                    reasonFa = mapped.messageFa,
                    diagnosticSummary = mapped.diagnosticSummary
                )
            }

            val calendarHtml = calendarHtmlResult.getOrElse { err ->
                if (err is CancellationException) throw err
                if (err is LoginFlowException) {
                    return@withContext TwoSourceMergeResult.PartialFailure(
                        failedSourceFa = "لاگین",
                        reasonFa = err.reasonFa,
                        isSessionExpired = err.isNeedsInteractive,
                        diagnosticSummary = err.diagnostics
                    )
                }
                val reason = if (isSslThrowable(err)) {
                    SSL_ERROR_MESSAGE_FA
                } else {
                    "دریافت صفحه تقویم/امروز ناموفق بود؛ کش قبلی حفظ شد."
                }
                return@withContext TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "تقویم/امروز",
                    reasonFa = reason,
                    diagnosticSummary = buildTechnicalSummary(err)
                )
            }
            val nodeRoomsHtml = nodeRoomsHtmlResult.getOrElse { err ->
                if (err is CancellationException) throw err
                if (err is LoginFlowException) {
                    return@withContext TwoSourceMergeResult.PartialFailure(
                        failedSourceFa = "لاگین",
                        reasonFa = err.reasonFa,
                        isSessionExpired = err.isNeedsInteractive,
                        diagnosticSummary = err.diagnostics
                    )
                }
                val reason = if (isSslThrowable(err)) {
                    SSL_ERROR_MESSAGE_FA
                } else {
                    "دریافت صفحه noderooms ناموفق بود؛ کش قبلی حفظ شد."
                }
                return@withContext TwoSourceMergeResult.PartialFailure(
                    failedSourceFa = "noderooms",
                    reasonFa = reason,
                    diagnosticSummary = buildTechnicalSummary(err)
                )
            }

            val calendarParsed = LmsCalendarParser(
                config = parserConfig,
                extraAllowedHost = extraBbbHost
            ).parse(calendarHtml)

            val nodeRoomsParsed = LmsNodeRoomsParser(
                extraAllowedHost = extraBbbHost
            ).parse(nodeRoomsHtml)

            LmsScheduleMerger.mergeResults(
                calendarResult = calendarParsed,
                nodeRoomsResult = nodeRoomsParsed
            )
        }
    }

    /**
     * Ensures WebView has a live authenticated LMS session cookie right before opening
     * a /jaam/joinfuture/<32hex> class link (since LMS cookies are session-only).
     */
    suspend fun ensureSessionForWebView(
        username: String?,
        password: String?
    ): WebViewSessionPrepResult = ensureSessionForWebViewWith {
        if (username.isNullOrBlank() || password.isNullOrEmpty()) {
            // Fall back to whatever cookie WebView already holds
            return@ensureSessionForWebViewWith if (!readWebViewCookies().isNullOrBlank()) {
                WebViewSessionPrepResult.Ready(null)
            } else {
                WebViewSessionPrepResult.Failed("اطلاعات ورود ذخیره نشده است؛ لطفاً از طریق تنظیمات وارد LMS شوید.")
            }
        }
        repeat(2) { attempt ->
            try {
                cookieJar.clear()
                when (val outcome = loginViaDashboard(username, password) {}) {
                    is LoginOutcome.Success -> {
                        syncCookiesToWebView()
                        return@ensureSessionForWebViewWith WebViewSessionPrepResult.Ready(outcome.userDisplayName)
                    }
                    is LoginOutcome.NeedsInteractive -> {
                        if (attempt == 1) {
                            return@ensureSessionForWebViewWith if (!readWebViewCookies().isNullOrBlank()) {
                                WebViewSessionPrepResult.Ready(null)
                            } else {
                                WebViewSessionPrepResult.Failed("مرحله لاگین: ${outcome.reasonFa}")
                            }
                        }
                    }
                    is LoginOutcome.Failure -> {
                        return@ensureSessionForWebViewWith WebViewSessionPrepResult.Failed("مرحله لاگین: ${outcome.reasonFa}")
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SSLException) {
                // Never auto-retry SSL errors and never expose raw Java SSL details
                return@ensureSessionForWebViewWith WebViewSessionPrepResult.Failed(
                    reasonFa = SSL_ERROR_MESSAGE_FA,
                    isSslError = true
                )
            } catch (e: SocketException) {
                if (attempt == 1) {
                    return@ensureSessionForWebViewWith if (!readWebViewCookies().isNullOrBlank()) {
                        WebViewSessionPrepResult.Ready(null)
                    } else {
                        WebViewSessionPrepResult.Failed(SOCKET_ERROR_MESSAGE_FA, isSslError = false)
                    }
                }
            } catch (e: IOException) {
                if (isSslThrowable(e)) {
                    return@ensureSessionForWebViewWith WebViewSessionPrepResult.Failed(
                        reasonFa = SSL_ERROR_MESSAGE_FA,
                        isSslError = true
                    )
                }
                if (attempt == 1) {
                    return@ensureSessionForWebViewWith if (!readWebViewCookies().isNullOrBlank()) {
                        WebViewSessionPrepResult.Ready(null)
                    } else {
                        WebViewSessionPrepResult.Failed(GENERIC_NETWORK_ERROR_MESSAGE_FA, isSslError = false)
                    }
                }
            } catch (e: Exception) {
                if (isSslThrowable(e)) {
                    return@ensureSessionForWebViewWith WebViewSessionPrepResult.Failed(
                        reasonFa = SSL_ERROR_MESSAGE_FA,
                        isSslError = true
                    )
                }
                if (attempt == 1) {
                    return@ensureSessionForWebViewWith if (!readWebViewCookies().isNullOrBlank()) {
                        WebViewSessionPrepResult.Ready(null)
                    } else {
                        WebViewSessionPrepResult.Failed(GENERIC_UNEXPECTED_ERROR_MESSAGE_FA, isSslError = false)
                    }
                }
            }
        }
        WebViewSessionPrepResult.Failed("مرحله لاگین: امکان برقراری نشست LMS فراهم نشد.")
    }

    /**
     * Serializes WebView session preparation under the shared [sessionMutex] and rethrows [CancellationException].
     */
    internal suspend fun ensureSessionForWebViewWith(
        action: suspend () -> WebViewSessionPrepResult
    ): WebViewSessionPrepResult = sessionMutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: SSLException) {
                WebViewSessionPrepResult.Failed(SSL_ERROR_MESSAGE_FA, isSslError = true)
            } catch (e: SocketException) {
                WebViewSessionPrepResult.Failed(SOCKET_ERROR_MESSAGE_FA, isSslError = false)
            } catch (e: Exception) {
                if (isSslThrowable(e)) {
                    WebViewSessionPrepResult.Failed(SSL_ERROR_MESSAGE_FA, isSslError = true)
                } else {
                    WebViewSessionPrepResult.Failed(GENERIC_UNEXPECTED_ERROR_MESSAGE_FA, isSslError = false)
                }
            }
        }
    }

    /**
     * Parses HTML captured directly from an authenticated WebView session on lms3.ui.ac.ir.
     */
    fun parseCalendarHtmlDirectly(
        html: String,
        parserConfig: CalendarParserConfig,
        extraBbbHost: String
    ): LmsSyncResult {
        val parser = LmsCalendarParser(config = parserConfig, extraAllowedHost = extraBbbHost)
        return when (val result = parser.parse(html)) {
            is CalendarParseResult.Success -> LmsSyncResult.Success(
                sessions = result.sessions,
                strategyUsed = "${result.strategyUsed} (نشست WebView)",
                emptyDaysFound = result.emptyDaysFound,
                dayHeadersFound = result.dayHeadersFound,
                loggedInUserName = result.userDisplayName,
                diagnostics = result.diagnostics
            )
            is CalendarParseResult.SessionExpired -> LmsSyncResult.AuthError(
                stepFa = "خواندن تقویم از WebView",
                messageFa = result.reasonFa,
                diagnosticSummary = "مطمئن شوید ابتدا داخل همین پنجره وارد داشبورد LMS شده‌اید و سپس صفحه تقویم را استخراج کنید."
            )
            is CalendarParseResult.ParseError -> LmsSyncResult.ParseError(
                stepFa = "تحلیل HTML تقویم WebView",
                messageFa = result.messageFa,
                diagnosticSummary = result.diagnosticSummary,
                diagnostics = result.diagnostics,
                loggedInAutomatically = false,
                loggedInUserName = result.userDisplayName,
                hasNonEmptyDays = result.hasNonEmptyDays
            )
        }
    }

    private fun readWebViewCookies(): String? {
        return try {
            CookieManager.getInstance().getCookie(LmsUrlPolicy.OFFICIAL_DASHBOARD_URL)
                ?.takeIf { it.isNotBlank() }
                ?: CookieManager.getInstance().getCookie(LmsUrlPolicy.OFFICIAL_CALENDAR_URL)
                    ?.takeIf { it.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    private fun syncCookiesToWebView() {
        try {
            val cm = CookieManager.getInstance()
            cm.setAcceptCookie(true)
            for (cookie in cookieJar.getAllOfficialCookies()) {
                val cookieStr = buildString {
                    append(cookie.name).append('=').append(cookie.value)
                    append("; Path=").append(cookie.path)
                    if (!cookie.hostOnly && cookie.domain.isNotBlank()) {
                        append("; Domain=").append(cookie.domain)
                    }
                    if (cookie.secure) append("; Secure")
                    if (cookie.httpOnly) append("; HttpOnly")
                }
                cm.setCookie(LmsUrlPolicy.OFFICIAL_DASHBOARD_URL, cookieStr)
            }
            cm.flush()
        } catch (_: Exception) {
            // Safe ignore in pure JVM unit tests
        }
    }

    internal data class HttpResponseSnapshot(
        val code: Int,
        val finalUrl: String,
        val body: String
    )

    private fun httpGet(url: String, extraCookieHeader: String?): HttpResponseSnapshot {
        val reqBuilder = Request.Builder().url(url).get()
        if (!extraCookieHeader.isNullOrBlank()) {
            reqBuilder.header("Cookie", extraCookieHeader)
        }
        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            return HttpResponseSnapshot(
                code = resp.code,
                finalUrl = resp.request.url.toString(),
                body = resp.body?.string().orEmpty()
            )
        }
    }

    internal sealed class LoginOutcome {
        data class Success(val userDisplayName: String?) : LoginOutcome()
        data class NeedsInteractive(
            val stepFa: String,
            val reasonFa: String,
            val diagnostics: String
        ) : LoginOutcome()
        data class Failure(
            val stepFa: String,
            val reasonFa: String,
            val diagnostics: String
        ) : LoginOutcome()
    }

    /**
     * Logs in via the verified University of Isfahan LMS dashboard: https://lms3.ui.ac.ir/
     * Simple form: username + password + login button (no CAPTCHA expected).
     */
    private fun loginViaDashboard(
        username: String,
        password: String,
        onStep: (String) -> Unit
    ): LoginOutcome {
        onStep("دریافت صفحه ورود داشبورد (lms3.ui.ac.ir)")
        val dashResp = httpGet(LmsUrlPolicy.OFFICIAL_DASHBOARD_URL, extraCookieHeader = null)
        if (!LmsUrlPolicy.isOfficialLmsCredentialUrl(dashResp.finalUrl)) {
            return LoginOutcome.NeedsInteractive(
                stepFa = "دریافت صفحه داشبورد",
                reasonFa = "سامانه LMS شما را به نشانی دیگری هدایت کرد. برای امنیت بیشتر، رمز عبور خودکار ارسال نشد؛ از «ورود دستی (WebView)» استفاده کنید.",
                diagnostics = "HTTP ${dashResp.code} | مقصد: ${dashResp.finalUrl}"
            )
        }
        if (dashResp.code !in 200..399) {
            return LoginOutcome.Failure(
                stepFa = "دریافت صفحه داشبورد",
                reasonFa = "سرور LMS در پاسخ به صفحه داشبورد خطای HTTP ${dashResp.code} داد.",
                diagnostics = "نشانی: ${dashResp.finalUrl}"
            )
        }

        val doc = Jsoup.parse(dashResp.body, dashResp.finalUrl)
        val hasPasswordField = doc.select("input[type=password]").isNotEmpty()
        if (!hasPasswordField) {
            // Check if already logged in on dashboard
            val userName = LmsCalendarParser.extractUserDisplayName(doc)
            if (isAuthenticatedDashboard(doc, userName)) {
                return LoginOutcome.Success(userName)
            }
            return LoginOutcome.NeedsInteractive(
                stepFa = "شناسایی فرم ورود در داشبورد",
                reasonFa = "فیلد رمز عبور در صفحه داشبورد https://lms3.ui.ac.ir/ پیدا نشد. از «ورود دستی (WebView)» استفاده کنید.",
                diagnostics = "HTTP ${dashResp.code} | عنوان: «${doc.title().take(40)}» | تعداد فرم‌ها: ${doc.select("form").size}"
            )
        }

        onStep("ارسال نام کاربری و رمز عبور به داشبورد LMS")
        val form = doc.select("form").firstOrNull { f -> f.select("input[type=password]").isNotEmpty() }
            ?: return LoginOutcome.NeedsInteractive(
                stepFa = "شناسایی فرم ورود در داشبورد",
                reasonFa = "فرم ورود شامل فیلد رمز عبور پیدا نشد. از «ورود دستی (WebView)» استفاده کنید.",
                diagnostics = "عنوان: «${doc.title().take(40)}»"
            )

        val rawAction = form.absUrl("action").ifBlank { dashResp.finalUrl }
        if (!LmsUrlPolicy.isOfficialLmsCredentialUrl(rawAction)) {
            return LoginOutcome.NeedsInteractive(
                stepFa = "بررسی امنیت مقصد فرم ورود",
                reasonFa = "مقصد فرم ورود خارج از دامنه رسمی lms3.ui.ac.ir است. ارسال رمز متوقف شد.",
                diagnostics = "action=$rawAction"
            )
        }

        val formBuilder = FormBody.Builder()
        var userFieldName = "username"
        var passFieldName = "password"
        var userFieldDetected = false

        for (input in form.select("input[name]")) {
            val name = input.attr("name").trim()
            if (name.isEmpty()) continue
            val type = input.attr("type").lowercase().trim()
            val value = input.attr("value")
            when (type) {
                "password" -> passFieldName = name
                "hidden" -> formBuilder.add(name, value)
                "submit" -> {
                    if (value.isNotEmpty()) formBuilder.add(name, value)
                }
                "checkbox", "radio" -> {
                    if (input.hasAttr("checked")) formBuilder.add(name, value.ifEmpty { "on" })
                }
                "", "text", "email", "number", "tel" -> {
                    val lower = name.lowercase()
                    if (!userFieldDetected ||
                        lower.contains("user") || lower.contains("mail") ||
                        lower.contains("code") || lower.contains("id") || lower.contains("login")
                    ) {
                        userFieldName = name
                        userFieldDetected = true
                    }
                }
            }
        }

        formBuilder.add(userFieldName, username.trim())
        formBuilder.add(passFieldName, password)

        val postReq = Request.Builder()
            .url(rawAction)
            .header("Referer", dashResp.finalUrl)
            .header("Origin", LmsUrlPolicy.OFFICIAL_LMS_BASE_URL)
            .post(formBuilder.build())
            .build()

        onStep("تایید نشست پس از ورود در داشبورد")
        httpClient.newCall(postReq).execute().use { resp ->
            val finalUrl = resp.request.url.toString()
            val body = resp.body?.string().orEmpty()
            val respDoc = Jsoup.parse(body, finalUrl)
            val respNorm = PersianTextUtils.normalizePersianForMatch(respDoc.body().text())

            val invalidSignals = listOf(
                "نام کاربری یا رمز",
                "نام کاربری یا کلمه عبور",
                "اطلاعات وارد شده صحیح نیست",
                "رمز عبور اشتباه",
                "کلمه عبور اشتباه",
                "invalid login",
                "incorrect"
            )
            if (invalidSignals.any { respNorm.contains(PersianTextUtils.normalizePersianForMatch(it)) }) {
                return LoginOutcome.Failure(
                    stepFa = "تایید نام کاربری و رمز عبور",
                    reasonFa = "نام کاربری یا رمز عبور توسط سامانه LMS پذیرفته نشد.",
                    diagnostics = "HTTP ${resp.code} | مقصد: $finalUrl"
                )
            }

            if (resp.code !in 200..399) {
                return LoginOutcome.Failure(
                    stepFa = "ارسال فرم ورود",
                    reasonFa = "خطای سرور هنگام ورود به داشبورد (HTTP ${resp.code}).",
                    diagnostics = "مقصد: $finalUrl"
                )
            }

            val stillHasPasswordForm = respDoc.select("input[type=password]").isNotEmpty()
            val userName = LmsCalendarParser.extractUserDisplayName(respDoc)
            if (stillHasPasswordForm && !isAuthenticatedDashboard(respDoc, userName)) {
                return LoginOutcome.Failure(
                    stepFa = "تایید نشست کاربری در داشبورد",
                    reasonFa = "پس از ارسال اطلاعات، داشبورد همچنان فرم ورود را نشان می‌دهد. نام کاربری/رمز عبور را بررسی کنید یا از «ورود دستی (WebView)» استفاده کنید.",
                    diagnostics = "HTTP ${resp.code} | فیلدهای ارسالی: ($userFieldName, $passFieldName) | عنوان: «${respDoc.title().take(40)}»"
                )
            }

            return LoginOutcome.Success(userName)
        }
    }

    private fun isAuthenticatedDashboard(doc: Document, userDisplayName: String?): Boolean {
        if (!userDisplayName.isNullOrBlank()) return true
        val text = PersianTextUtils.normalizePersianForMatch(doc.body().text())
        val authSignals = listOf("خروج", "logout", "sign out", "تقویم", "درس های من", "دروس من", "پروفایل", "میز کار")
        val matches = authSignals.count { text.contains(PersianTextUtils.normalizePersianForMatch(it)) }
        val hasCalendarLink = doc.select("a[href*='/pages/calendar']").isNotEmpty()
        val hasLogoutOrProfile = doc.select("a[href*='logout'], a[href*='profile'], .user-name, .usermenu").isNotEmpty()
        val hasLoginForm = doc.select("input[type=password]").isNotEmpty()
        return hasCalendarLink || hasLogoutOrProfile || matches >= 2 || (!hasLoginForm && text.length > 60 && !text.contains("ورود به سامانه"))
    }
}
