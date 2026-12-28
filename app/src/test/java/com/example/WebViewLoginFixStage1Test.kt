package com.example

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.domain.AppSettings
import com.example.domain.ClassSession
import com.example.domain.LmsLoginCheckState
import com.example.domain.NodeRoomSessionState
import com.example.domain.SchedulerSnapshot
import com.example.domain.ServerClock
import com.example.network.LmsSessionClient
import com.example.ui.MainViewModel
import com.example.ui.ScheduleScreen
import com.example.ui.SyncBannerState
import com.example.ui.handleLoginWebViewSslErrorAction
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.lang.reflect.Constructor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WebViewLoginFixStage1Test {

    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    private val validCalendarHtml = """
        <!DOCTYPE html>
        <html lang="fa" dir="rtl">
          <head><title>تقویم کلاس‌های آنلاین</title></head>
          <body>
            <header>
              <span class="user-name">سارا محمدی</span>
            </header>
            <main class="calendar-wrapper">
              <div class="day-section">
                <h4 class="day-header">دوشنبه - 7 دی ماه 1405</h4>
                <div class="dattime">
                  <a class="wp_init" href="/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa">
                    «ساختمان داده - جلسه 12 » شروع از ساعت 10:00 در کلاس ساختمان داده
                  </a>
                </div>
              </div>
            </main>
          </body>
        </html>
    """.trimIndent()

    private val expiredCalendarHtml = """
        <!doctype html>
        <html lang="fa">
        <body>
            <form action="/login">
                <input type="text" name="username" />
                <input type="password" name="password" />
            </form>
        </body>
        </html>
    """.trimIndent()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val app = ApplicationProvider.getApplicationContext<Application>()
        runCatching {
            WorkManager.initialize(app, Configuration.Builder().build())
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newCleanApp(): LmsAssistantApp {
        return ApplicationProvider.getApplicationContext<Application>() as LmsAssistantApp
    }

    private fun projectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".")
        return if (File(cwd, "metadata.json").exists()) cwd else cwd.parentFile ?: cwd
    }

    @Test
    fun `computeHasActiveSession follows OR rule and is false only when none hold`() {
        assertFalse(
            MainViewModel.computeHasActiveSession(
                hasCredentials = false,
                loginCheckState = LmsLoginCheckState.UNKNOWN,
                hasLiveSessions = false
            )
        )
        assertFalse(
            MainViewModel.computeHasActiveSession(
                hasCredentials = false,
                loginCheckState = LmsLoginCheckState.FAILED,
                hasLiveSessions = false
            )
        )
        assertTrue(
            MainViewModel.computeHasActiveSession(
                hasCredentials = true,
                loginCheckState = LmsLoginCheckState.UNKNOWN,
                hasLiveSessions = false
            )
        )
        assertTrue(
            MainViewModel.computeHasActiveSession(
                hasCredentials = false,
                loginCheckState = LmsLoginCheckState.VERIFIED,
                hasLiveSessions = false
            )
        )
        assertTrue(
            MainViewModel.computeHasActiveSession(
                hasCredentials = false,
                loginCheckState = LmsLoginCheckState.FAILED,
                hasLiveSessions = true
            )
        )
    }

    @Test
    fun `ScheduleScreen opens class list and hero card when hasActiveSession is true without password`() {
        val now = 1_735_000_000_000L
        val session = ClassSession(
            id = "wv_live_1",
            title = "الگوریتم‌های پیشرفته",
            startTimeMillis = now - 10 * 60_000L,
            endTimeMillis = now + 50 * 60_000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/abc123",
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )

        composeRule.setContent {
            UiLmsAssistantTheme {
                ScheduleScreen(
                    sessions = listOf(session),
                    settings = AppSettings(autoJoinEnabled = true),
                    schedulerSnapshot = SchedulerSnapshot(
                        notificationsGranted = true,
                        exactAlarmGranted = true,
                        batteryUnrestricted = true,
                        fullScreenIntentGranted = true
                    ),
                    hasActiveSession = true,
                    maskedUsername = "سارا محمدی",
                    syncState = SyncBannerState.Idle,
                    onLoginClick = {},
                    onWebViewLoginClick = {},
                    onRefreshClick = {},
                    onToggleOperationMode = {},
                    onRescheduleClick = {},
                    onRequestNotificationPermission = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                    onJoinSessionClick = {},
                    onOpenTestRoomClick = {},
                    serverClock = ServerClock { now },
                    animationsEnabled = false
                )
            }
        }

        // Gate is open: refresh button, live section, and class card are visible; login hero button is hidden
        composeRule.onNodeWithTag("refresh_schedule_button").assertIsDisplayed()
        composeRule.onNodeWithTag("live_sessions_section_header").assertIsDisplayed()
        composeRule.onNodeWithTag("hero_login_button").assertDoesNotExist()
        composeRule.onNodeWithTag("hero_join_next_button").assertIsDisplayed()
    }

    @Test
    fun `ScheduleScreen hides class list and shows login hero when hasActiveSession is false`() {
        val now = 1_735_000_000_000L
        val session = ClassSession(
            id = "wv_hidden_1",
            title = "فیزیک پایه",
            startTimeMillis = now - 5 * 60_000L,
            endTimeMillis = now + 45 * 60_000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/xyz789",
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )

        composeRule.setContent {
            UiLmsAssistantTheme {
                ScheduleScreen(
                    sessions = listOf(session),
                    settings = AppSettings(autoJoinEnabled = true),
                    schedulerSnapshot = SchedulerSnapshot(),
                    hasActiveSession = false,
                    maskedUsername = null,
                    syncState = SyncBannerState.Idle,
                    onLoginClick = {},
                    onWebViewLoginClick = {},
                    onRefreshClick = {},
                    onToggleOperationMode = {},
                    onRescheduleClick = {},
                    onRequestNotificationPermission = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                    onJoinSessionClick = {},
                    onOpenTestRoomClick = {},
                    serverClock = ServerClock { now },
                    animationsEnabled = false
                )
            }
        }

        composeRule.onNodeWithTag("hero_login_button").assertIsDisplayed()
        composeRule.onNodeWithText("قدم بعدی: ورود به حساب").assertIsDisplayed()
        composeRule.onNodeWithTag("refresh_schedule_button").assertDoesNotExist()
        composeRule.onNodeWithTag("live_sessions_section_header").assertDoesNotExist()
    }

    @Test
    fun `SSL error banner hides page-login button when suggestInteractiveLogin is false`() {
        composeRule.setContent {
            UiLmsAssistantTheme {
                ScheduleScreen(
                    sessions = emptyList(),
                    settings = AppSettings(),
                    schedulerSnapshot = SchedulerSnapshot(),
                    hasActiveSession = false,
                    maskedUsername = null,
                    syncState = SyncBannerState.Error(
                        stepFa = "گواهی امنیتی",
                        messageFa = LmsSessionClient.SSL_ERROR_MESSAGE_FA,
                        suggestInteractiveLogin = false,
                        suggestViewReport = false
                    ),
                    onLoginClick = {},
                    onWebViewLoginClick = {},
                    onRefreshClick = {},
                    onToggleOperationMode = {},
                    onRescheduleClick = {},
                    onRequestNotificationPermission = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                    onJoinSessionClick = {},
                    onOpenTestRoomClick = {},
                    animationsEnabled = false
                )
            }
        }

        composeRule.onNodeWithTag("sync_status_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("banner_webview_login_button").assertDoesNotExist()
        composeRule.onNodeWithTag("banner_retry_button").assertIsDisplayed()
    }

    @Test
    fun `error banner shows page-login button when suggestInteractiveLogin is true`() {
        composeRule.setContent {
            UiLmsAssistantTheme {
                ScheduleScreen(
                    sessions = emptyList(),
                    settings = AppSettings(),
                    schedulerSnapshot = SchedulerSnapshot(),
                    hasActiveSession = false,
                    maskedUsername = null,
                    syncState = SyncBannerState.Error(
                        stepFa = "ورود به LMS",
                        messageFa = "نشست شما منقضی شده است.",
                        suggestInteractiveLogin = true,
                        suggestViewReport = false
                    ),
                    onLoginClick = {},
                    onWebViewLoginClick = {},
                    onRefreshClick = {},
                    onToggleOperationMode = {},
                    onRescheduleClick = {},
                    onRequestNotificationPermission = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                    onJoinSessionClick = {},
                    onOpenTestRoomClick = {},
                    animationsEnabled = false
                )
            }
        }

        composeRule.onNodeWithTag("banner_webview_login_button").assertIsDisplayed()
        composeRule.onNodeWithTag("banner_retry_button").assertIsDisplayed()
    }

    @Test
    fun `WebView SSL error handler strictly calls cancel and never proceed`() {
        val cancelled = AtomicBoolean(false)
        var capturedMsg: String? = null

        handleLoginWebViewSslErrorAction(
            onCancel = { cancelled.set(true) },
            onSslErrorMessage = { msg -> capturedMsg = msg }
        )

        assertTrue("handler.cancel() must be called on SSL error", cancelled.get())
        assertEquals(LmsSessionClient.SSL_ERROR_MESSAGE_FA, capturedMsg)

        // Source-level audit for LoginDialogs.kt: both WebViewClients handle SSL error with cancel, flush cookies, no .proceed(
        val loginDialogsSrc = File(projectRoot(), "app/src/main/java/com/example/ui/LoginDialogs.kt").readText()
        assertFalse("LoginDialogs.kt must never call handler.proceed()", loginDialogsSrc.contains(".proceed("))
        assertTrue("handleLoginWebViewSslError must call handler?.cancel()", loginDialogsSrc.contains("onCancel = { handler?.cancel() }"))
        val sslOverrideCount = Regex("override fun onReceivedSslError").findAll(loginDialogsSrc).count()
        assertTrue("Expected onReceivedSslError override in both main and popup WebViewClients", sslOverrideCount >= 2)
        assertTrue("LoginDialogs.kt must call CookieManager.getInstance().flush()", loginDialogsSrc.contains("CookieManager.getInstance().flush()"))
    }

    @Test
    fun `WebView login closes dialog only after save under session lock on IO and syncs server clock`() = runTest {
        val app = newCleanApp()
        val container = app.container
        container.credentialVault.clear()
        container.repository.clearAllSessions()
        container.clearDiagnostic()

        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "test-io-thread") }
        val ioDispatchCount = AtomicInteger(0)
        val clockSyncCalls = AtomicInteger(0)
        val clockSyncThreadNames = mutableListOf<String>()
        val trackingIoDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                ioDispatchCount.incrementAndGet()
                ioExecutor.execute(block)
            }
        }

        val vm = MainViewModel(app)
        vm.ioDispatcher = trackingIoDispatcher
        vm.serverClockSyncer = {
            // Confirm dialog is already closed only after persistence completed
            assertFalse("Dialog must stay closed after save when syncing clock", vm.showWebViewLogin.value)
            assertEquals(LmsLoginCheckState.VERIFIED, container.loginCheckState.value)
            clockSyncThreadNames.add(Thread.currentThread().name)
            clockSyncCalls.incrementAndGet()
            true
        }

        val activeCollector = backgroundScope.launch { vm.hasActiveSession.collect {} }
        val nameCollector = backgroundScope.launch { vm.displayUserName.collect {} }

        try {
            vm.openWebViewLogin()
            assertTrue(vm.showWebViewLogin.value)
            assertFalse(vm.hasCredentials.value)
            assertFalse(vm.hasActiveSession.value)

            // Hold sessionMutex to prove dialog does NOT close before lock is acquired & save finishes
            container.lmsClient.sessionMutex.lock()
            val captureJob = vm.saveCapturedWebViewCalendarAsync(validCalendarHtml)
            testScheduler.runCurrent()

            // Give the IO thread a moment to block on sessionMutex
            Thread.sleep(60L)
            assertTrue(
                "WebView login dialog MUST remain open while session lock is still held",
                vm.showWebViewLogin.value
            )
            assertEquals(
                "Login state must not be VERIFIED before locked save runs",
                LmsLoginCheckState.UNKNOWN,
                container.loginCheckState.value
            )

            // Now release the mutex so locked IO save completes
            container.lmsClient.sessionMutex.unlock()
            withTimeout(5_000L) {
                while (captureJob.isActive) {
                    advanceUntilIdle()
                    Thread.sleep(10L)
                }
            }
            advanceUntilIdle()

            assertFalse("Dialog must close after save completes", vm.showWebViewLogin.value)
            assertTrue("Save must have dispatched onto IO dispatcher", ioDispatchCount.get() >= 2)
            assertEquals("Server clock must sync after WebView login completes", 1, clockSyncCalls.get())
            assertTrue(
                "Server clock sync must run on IO thread, actual=$clockSyncThreadNames",
                clockSyncThreadNames.isNotEmpty() && clockSyncThreadNames.all { it.startsWith("test-io-thread") }
            )
            assertFalse("No password should be stored", vm.hasCredentials.value)
            assertEquals(LmsLoginCheckState.VERIFIED, container.loginCheckState.value)
            assertTrue(
                "Parsed session must be persisted before dialog closes",
                container.repository.getLiveSessions().any { it.title.contains("ساختمان داده") }
            )
            assertTrue(
                "hasActiveSession must be true after WebView login even without stored credentials",
                vm.hasActiveSession.first { it }
            )
            assertEquals("سارا محمدی", vm.displayUserName.first { it != null })

            // Verify expired HTML does NOT close dialog or trigger server clock sync
            vm.openWebViewLogin()
            val failedJob = vm.saveCapturedWebViewCalendarAsync(expiredCalendarHtml)
            withTimeout(5_000L) {
                while (failedJob.isActive) {
                    advanceUntilIdle()
                    Thread.sleep(10L)
                }
            }
            advanceUntilIdle()
            assertTrue("Dialog must stay open when captured HTML is expired/invalid", vm.showWebViewLogin.value)
            assertEquals("Server clock must not sync on failed capture", 1, clockSyncCalls.get())
        } finally {
            if (container.lmsClient.sessionMutex.isLocked) {
                container.lmsClient.sessionMutex.unlock()
            }
            activeCollector.cancel()
            nameCollector.cancel()
            ioExecutor.shutdownNow()
        }
    }
}
