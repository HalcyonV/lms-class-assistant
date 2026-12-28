package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.domain.ClassSession
import com.example.domain.LmsLoginCheckState
import com.example.domain.LogCategory
import com.example.domain.TwoSourceMergeResult
import com.example.domain.LmsUrlPolicy
import com.example.network.LmsSessionClient
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage6SyncAndWorkerTest {

    private val validCalendarHtml = """
        <html dir="rtl"><body>
          <header><a href="/logout">خروج</a></header>
          <main>
            <h4>یک‌شنبه - 6 دی ماه 1405</h4>
            <div class="dattime">
              <a href="/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">اندیشه اسلامی 2 06-جلسه 15 » شروع از ساعت 14:00 در کلاس اندیشه اسلامی 2 06</a>
            </div>
          </main>
        </body></html>
    """.trimIndent()

    private val validNodeRoomsHtml = """
        <html dir="rtl"><body>
          <header><a href="/logout">خروج</a></header>
          <main>
            <div class="room">
              <a href="/jaam/joinfast/1111111111111111AAAAAAAAAAAAAAAA/55">اندیشه اسلامی 2 06-جلسه 15 ۰۶ دی ۰۵ ساعت ۱۴:۰۰ - ۱۶:۰۰ زمان برگزاری</a>
            </div>
          </main>
        </body></html>
    """.trimIndent()

    private val loginPage200Html = """
        <html dir="rtl"><body>
          <form action="/login" method="post">
            <input type="text" name="username" />
            <input type="password" name="password" />
            <button type="submit">ورود</button>
          </form>
        </body></html>
    """.trimIndent()

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Test
    fun `200 OK expired calendar triggers fresh login and re-fetch returning CompleteSuccess`() = runTest {
        val client = LmsSessionClient()
        var loginCalls = 0
        var clearCalls = 0
        var syncCalls = 0
        var getCalls = 0

        val result = client.executeMergedScheduleFetch(
            username = "4001234",
            password = "secret",
            readCookies = { "PHPSESSID=stale" },
            clearCookies = { clearCalls++ },
            syncCookies = { syncCalls++ },
            performLogin = { _, _ ->
                loginCalls++
                LmsSessionClient.LoginOutcome.Success("کاربر تست")
            },
            performGet = { url, _ ->
                getCalls++
                val isRetry = loginCalls > 0
                val body = when {
                    url == LmsUrlPolicy.OFFICIAL_CALENDAR_URL && !isRetry -> loginPage200Html
                    url == LmsUrlPolicy.OFFICIAL_CALENDAR_URL -> validCalendarHtml
                    else -> validNodeRoomsHtml
                }
                LmsSessionClient.HttpResponseSnapshot(code = 200, finalUrl = url, body = body)
            }
        )

        assertTrue("Expected CompleteSuccess after 200 OK expired login, got $result", result is TwoSourceMergeResult.CompleteSuccess)
        assertEquals(1, loginCalls)
        assertEquals(1, clearCalls)
        assertEquals(1, syncCalls)
        assertEquals(4, getCalls)
    }

    @Test
    fun `200 OK expired noderooms triggers fresh login and re-fetch`() = runTest {
        val client = LmsSessionClient()
        var loginCalls = 0

        val result = client.executeMergedScheduleFetch(
            username = "4001234",
            password = "secret",
            readCookies = { "PHPSESSID=stale" },
            clearCookies = {},
            syncCookies = {},
            performLogin = { _, _ ->
                loginCalls++
                LmsSessionClient.LoginOutcome.Success("کاربر تست")
            },
            performGet = { url, _ ->
                val isRetry = loginCalls > 0
                val body = when {
                    url == LmsUrlPolicy.OFFICIAL_NODEROOMS_URL && !isRetry -> loginPage200Html
                    url == LmsUrlPolicy.OFFICIAL_CALENDAR_URL -> validCalendarHtml
                    else -> validNodeRoomsHtml
                }
                LmsSessionClient.HttpResponseSnapshot(code = 200, finalUrl = url, body = body)
            }
        )

        assertTrue(result is TwoSourceMergeResult.CompleteSuccess)
        assertEquals(1, loginCalls)
    }

    @Test
    fun `expired 200 OK after already logging in fresh does NOT trigger double login`() = runTest {
        val client = LmsSessionClient()
        var loginCalls = 0

        val result = client.executeMergedScheduleFetch(
            username = "4001234",
            password = "secret",
            readCookies = { null },
            clearCookies = {},
            syncCookies = {},
            performLogin = { _, _ ->
                loginCalls++
                LmsSessionClient.LoginOutcome.Success(null)
            },
            performGet = { url, _ ->
                LmsSessionClient.HttpResponseSnapshot(code = 200, finalUrl = url, body = loginPage200Html)
            }
        )

        assertTrue(result is TwoSourceMergeResult.PartialFailure)
        val fail = result as TwoSourceMergeResult.PartialFailure
        assertTrue(fail.isSessionExpired)
        assertEquals(LmsSessionClient.PartialFailureKind.SESSION_EXPIRED, LmsSessionClient.classifyPartialFailure(fail))
        assertEquals(1, loginCalls)
    }

    @Test
    fun `SSL exception on initial GET never retries and never triggers login`() = runTest {
        val client = LmsSessionClient()
        var loginCalls = 0
        var getCalls = 0

        val result = client.executeMergedScheduleFetch(
            username = "4001234",
            password = "secret",
            readCookies = { "PHPSESSID=active" },
            clearCookies = {},
            syncCookies = {},
            performLogin = { _, _ ->
                loginCalls++
                LmsSessionClient.LoginOutcome.Success(null)
            },
            performGet = { _, _ ->
                getCalls++
                throw SSLHandshakeException("CertPathValidatorException: untrusted")
            }
        )

        assertEquals(0, loginCalls)
        assertEquals(1, getCalls)
        assertTrue(result is TwoSourceMergeResult.PartialFailure)
        val fail = result as TwoSourceMergeResult.PartialFailure
        assertEquals(LmsSessionClient.SSL_ERROR_MESSAGE_FA, fail.reasonFa)
        assertEquals(LmsSessionClient.PartialFailureKind.SSL, LmsSessionClient.classifyPartialFailure(fail))
    }

    @Test
    fun `SSL wrapped in IOException never retries and classifies as SSL`() = runTest {
        val client = LmsSessionClient()
        var loginCalls = 0

        val result = client.executeMergedScheduleFetch(
            username = "4001234",
            password = "secret",
            readCookies = { "PHPSESSID=active" },
            clearCookies = {},
            syncCookies = {},
            performLogin = { _, _ ->
                loginCalls++
                LmsSessionClient.LoginOutcome.Success(null)
            },
            performGet = { _, _ ->
                throw IOException("wrap", SSLHandshakeException("bad cert"))
            }
        )

        assertEquals(0, loginCalls)
        val fail = result as TwoSourceMergeResult.PartialFailure
        assertEquals(LmsSessionClient.SSL_ERROR_MESSAGE_FA, fail.reasonFa)
        assertEquals(LmsSessionClient.PartialFailureKind.SSL, LmsSessionClient.classifyPartialFailure(fail))
    }

    @Test
    fun `non-SSL HTTP 503 triggers one fresh login unlike SSL`() = runTest {
        val client = LmsSessionClient()
        var loginCalls = 0

        val result = client.executeMergedScheduleFetch(
            username = "4001234",
            password = "secret",
            readCookies = { "PHPSESSID=stale" },
            clearCookies = {},
            syncCookies = {},
            performLogin = { _, _ ->
                loginCalls++
                LmsSessionClient.LoginOutcome.Success(null)
            },
            performGet = { url, _ ->
                if (loginCalls == 0) {
                    LmsSessionClient.HttpResponseSnapshot(code = 503, finalUrl = url, body = "")
                } else {
                    val body = if (url == LmsUrlPolicy.OFFICIAL_CALENDAR_URL) validCalendarHtml else validNodeRoomsHtml
                    LmsSessionClient.HttpResponseSnapshot(code = 200, finalUrl = url, body = body)
                }
            }
        )

        assertEquals(1, loginCalls)
        assertTrue(result is TwoSourceMergeResult.CompleteSuccess)
    }

    @Test
    fun `classifyPartialFailure separates SSL, session expired, auth, transient network, and parse failures`() {
        val ssl = TwoSourceMergeResult.PartialFailure("دریافت صفحات", LmsSessionClient.SSL_ERROR_MESSAGE_FA)
        assertEquals(LmsSessionClient.PartialFailureKind.SSL, LmsSessionClient.classifyPartialFailure(ssl))

        val expired = TwoSourceMergeResult.PartialFailure("تقویم/امروز", "نشست منقضی شد", isSessionExpired = true)
        assertEquals(LmsSessionClient.PartialFailureKind.SESSION_EXPIRED, LmsSessionClient.classifyPartialFailure(expired))

        val auth = TwoSourceMergeResult.PartialFailure("لاگین", "رمز اشتباه است", isSessionExpired = false)
        assertEquals(LmsSessionClient.PartialFailureKind.AUTH, LmsSessionClient.classifyPartialFailure(auth))

        val net = TwoSourceMergeResult.PartialFailure(
            failedSourceFa = "دریافت صفحات",
            reasonFa = LmsSessionClient.GENERIC_NETWORK_ERROR_MESSAGE_FA,
            diagnosticSummary = "SocketTimeoutException: timed out"
        )
        assertEquals(LmsSessionClient.PartialFailureKind.TRANSIENT_NETWORK, LmsSessionClient.classifyPartialFailure(net))

        val parse = TwoSourceMergeResult.PartialFailure(
            failedSourceFa = "تقویم/امروز",
            reasonFa = "تقویم خوانده شد ولی جلسات شناخته نشدند.",
            diagnosticSummary = "عنوان: تقویم"
        )
        assertEquals(LmsSessionClient.PartialFailureKind.PARSE_OR_PARTIAL, LmsSessionClient.classifyPartialFailure(parse))
    }

    @Test
    fun `handleSilentSyncResult preserves cache and logs distinct SSL, transient network, and session errors`() = runTest {
        val app = ApplicationProvider.getApplicationContext<LmsAssistantApp>()
        val container = app.container
        container.repository.clearAllSessions()
        container.repository.clearLogs()
        container.recordLoginVerification(LmsLoginCheckState.VERIFIED)

        val cached = ClassSession(
            id = "cached_hex_id",
            title = "پایگاه داده",
            startTimeMillis = 10_000L,
            endTimeMillis = 16_000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/aaaa1111bbbb2222cccc3333dddd4444/99"
        )
        container.repository.saveSyncedSessions(listOf(cached))

        // 1) SSL error: cache preserved, login NOT marked FAILED, SSL log written
        val sslOk = container.handleSilentSyncResult(
            TwoSourceMergeResult.PartialFailure(
                failedSourceFa = "دریافت صفحات",
                reasonFa = LmsSessionClient.SSL_ERROR_MESSAGE_FA,
                diagnosticSummary = "SSLHandshakeException: bad cert"
            ),
            autoJoinEnabled = true
        )
        assertFalse(sslOk)
        assertEquals(listOf("cached_hex_id"), container.repository.getLiveSessions().map { it.id })
        assertEquals(LmsLoginCheckState.VERIFIED, container.loginCheckState.value)

        // 2) Transient network error: cache preserved, login NOT marked FAILED, transient network log written
        val netOk = container.handleSilentSyncResult(
            TwoSourceMergeResult.PartialFailure(
                failedSourceFa = "دریافت صفحات",
                reasonFa = LmsSessionClient.GENERIC_NETWORK_ERROR_MESSAGE_FA,
                diagnosticSummary = "SocketTimeoutException: timeout"
            ),
            autoJoinEnabled = true
        )
        assertFalse(netOk)
        assertEquals(listOf("cached_hex_id"), container.repository.getLiveSessions().map { it.id })
        assertEquals(LmsLoginCheckState.VERIFIED, container.loginCheckState.value)

        // 3) Session expired: cache preserved, login marked FAILED, AUTH log written
        val expOk = container.handleSilentSyncResult(
            TwoSourceMergeResult.PartialFailure(
                failedSourceFa = "تقویم/امروز",
                reasonFa = "نشست کاربری منقضی شده است.",
                isSessionExpired = true,
                diagnosticSummary = "login form"
            ),
            autoJoinEnabled = true
        )
        assertFalse(expOk)
        assertEquals(listOf("cached_hex_id"), container.repository.getLiveSessions().map { it.id })
        assertEquals(LmsLoginCheckState.FAILED, container.loginCheckState.value)

        val logs = container.repository.observeLogs().first()
        assertTrue(logs.any { it.category == LogCategory.ERROR && it.message.contains("SSL") && it.message.contains("کش قبلی حفظ شد") })
        assertTrue(logs.any { it.category == LogCategory.ERROR && it.message.contains("خطای شبکه موقت") && it.message.contains("کش قبلی حفظ شد") })
        assertTrue(logs.any { it.category == LogCategory.AUTH && it.message.contains("نشست") && it.message.contains("کش قبلی حفظ شد") })
    }

    @Test
    fun `MainViewModel uses fetchAndParseMergedSchedule and ScheduleSyncWorker avoids duplicate scheduling`() {
        val vmSource = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        val refreshStart = vmSource.indexOf("fun refreshSchedule(")
        val refreshEnd = vmSource.indexOf("internal suspend fun handleMergedSyncResult(")
        val refreshBody = vmSource.substring(refreshStart, refreshEnd)
        assertTrue(refreshBody.contains("fetchAndParseMergedSchedule("))
        assertTrue(refreshBody.contains("handleMergedSyncResult("))

        val appSource = resolveProjectFile("app/src/main/java/com/example/LmsAssistantApp.kt").readText()
        val silentStart = appSource.indexOf("suspend fun syncScheduleSilently()")
        val silentEnd = appSource.indexOf("class LmsAssistantApp")
        val silentBody = appSource.substring(silentStart, silentEnd)
        assertTrue(silentBody.contains("fetchAndParseMergedSchedule("))
        assertTrue(silentBody.contains("enqueueBackupWorker = false"))

        val schedSource = resolveProjectFile("app/src/main/java/com/example/scheduler/ClassScheduler.kt").readText()
        val workerStart = schedSource.indexOf("class ScheduleSyncWorker(")
        val workerBody = schedSource.substring(workerStart)
        assertTrue(workerBody.contains("enqueueBackupWorker = false"))
        assertTrue(workerBody.contains("if (!synced)"))
        assertFalse(workerBody.contains("بررسی پس‌زمینه برنامه نیاز به ورود دستی یا شبکه دارد."))
    }
}
