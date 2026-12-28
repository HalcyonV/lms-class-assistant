package com.example

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.domain.AppSettings
import com.example.domain.ChatMessageMode
import com.example.domain.ChatTimePolicy
import com.example.domain.ClassSession
import com.example.domain.FarewellChatCounter
import com.example.domain.FarewellSettings
import com.example.domain.FarewellTriggerDecision
import com.example.domain.GreetingSettings
import com.example.domain.LmsLoginCheckState
import com.example.domain.SchedulerSnapshot
import com.example.domain.ServerClock
import com.example.domain.TwoSourceMergeResult
import com.example.domain.UserAttendanceStatus
import com.example.network.LmsSessionClient
import com.example.scheduler.ClassScheduler
import com.example.session.BbbAutomationScripts
import com.example.session.SessionCompletedOverlay
import com.example.ui.SettingsScreen
import com.example.ui.SyncBannerState
import com.example.ui.SyncStatusBanner
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FinalStage15FixesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun formatHttpDate(epochMillis: Long): String {
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        return fmt.format(Date(epochMillis))
    }

    // 1) Relative timers in SessionActivity use SystemClock.elapsedRealtime() exclusively
    @Test
    fun `item1 SessionActivity uses monotonic elapsedRealtime for all relative timers`() {
        val src = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        assertTrue(src.contains("import android.os.SystemClock"))
        assertTrue(src.contains("private fun monotonicNowMillis(): Long = SystemClock.elapsedRealtime()"))
        assertFalse(
            "loadStartedMillis must never be assigned System.currentTimeMillis()",
            src.contains("loadStartedMillis = System.currentTimeMillis()")
        )
        assertFalse(
            "loadStartedMillis must never be compared against serverNow",
            src.contains("serverNow - loadStartedMillis")
        )
        assertFalse(
            "waiting timers must not subtract from serverNow",
            src.contains("serverNow - waitingSinceMillis")
        )
        assertFalse(
            "lastWaitingReloadMillis must not subtract from serverNow",
            src.contains("serverNow - lastWaitingReloadMillis")
        )
        assertFalse(
            "lastWaitingSessionRenewMillis must not subtract from serverNow",
            src.contains("serverNow - lastWaitingSessionRenewMillis")
        )
        assertFalse(
            "lastGreetingAttemptMillis must not subtract from serverNow",
            src.contains("serverNow - lastGreetingAttemptMillis")
        )
        assertTrue(src.contains("effectiveLoadElapsed >= SessionStage4Rules.BBB_LOADING_TIMEOUT_MILLIS"))
        assertTrue(src.contains("nowMillis = monotonicNow"))
        assertTrue(src.contains("monotonicNow - waitingSinceMillis"))
        assertTrue(src.contains("monotonicNow - lastWaitingReloadMillis"))
        assertTrue(src.contains("monotonicNow - lastWaitingSessionRenewMillis"))
        assertTrue(src.contains("monotonicNow - lastGreetingAttemptMillis"))
        assertTrue(src.contains("nowMillis = monotonicNow"))
        assertFalse(
            "audio tap throttle must not use wall clock",
            Regex("fun updateAudioFromInspection[\\s\\S]{0,900}System\\.currentTimeMillis\\(\\)").containsMatchIn(src)
        )
    }

    // 2) stopWaitingGracefully cancels pending renewal job and exposes working retry button
    @Test
    fun `item2 stopWaitingGracefully cancels renewal job and overlay retry button triggers callback`() {
        var retried = 0
        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SessionCompletedOverlay(
                        reasonText = "استاد پس از ۶۰ دقیقه وارد جلسه نشد؛ انتظار متوقف شد.",
                        titleText = "انتظار متوقف شد",
                        subtitleText = "برای بررسی مجدد کلاس روی «تلاش مجدد» بزنید.",
                        onRetry = { retried++ }
                    )
                }
            }
        }
        composeTestRule.onNodeWithText("انتظار متوقف شد").assertIsDisplayed()
        composeTestRule.onNodeWithTag("session_retry_button").assertIsDisplayed().performClick()
        assertEquals(1, retried)

        val src = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        assertTrue(src.contains("waitingSessionRenewJob?.cancel()"))
        assertTrue(src.contains("waitingStoppedState.value = true"))
        assertTrue(src.contains("private fun retryWaitingSession("))
        assertTrue(src.contains("LaunchedEffect(readyToLoad, retryGeneration)"))
    }

    // 3) SSL and redirect hop validation for ui.ac.ir subdomains
    @Test
    fun `item3 redirect hop validation allows ui_ac_ir HTTPS and rejects foreign hosts and HTTP downgrades`() {
        LmsSessionClient.validateRedirectHopUrl("https://ui.ac.ir/")
        LmsSessionClient.validateRedirectHopUrl("https://lms3.ui.ac.ir/pages/calendar/")
        LmsSessionClient.validateRedirectHopUrl("https://vc2.ui.ac.ir/html5client/join")

        val badUrls = listOf(
            "http://lms3.ui.ac.ir/pages/calendar/",
            "http://vc2.ui.ac.ir/join",
            "https://evil.example.com/lms",
            "https://ui.ac.ir.evil.com/",
            "https://lms3.ui.ac.ir:8443/"
        )
        for (bad in badUrls) {
            try {
                LmsSessionClient.validateRedirectHopUrl(bad)
                fail("Expected IOException for disallowed redirect URL: $bad")
            } catch (_: IOException) {
                // expected
            }
        }

        val clientSrc = resolveProjectFile("app/src/main/java/com/example/network/LmsSessionClient.kt").readText()
        assertTrue(clientSrc.contains(".addNetworkInterceptor"))
        assertTrue(clientSrc.contains("validateRedirectHopUrl(req.url.toString())"))
        val sessionSrc = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        assertTrue(sessionSrc.contains("handler?.cancel()"))
        assertFalse(sessionSrc.contains("handler?.proceed()"))
    }

    // 4) BbbAutomationScripts converts NBSP to regular ASCII space
    @Test
    fun `item4 BbbAutomationScripts replaces NBSP with space instead of deleting it`() {
        val inspect = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        val observer = BbbAutomationScripts.buildInstallChatObserverJs("علی رضایی")

        assertFalse("INSPECT_BBB_ROOM_JS must not delete \\u00a0", inspect.contains("[\\u00a0\\u00ad"))
        assertTrue("INSPECT_BBB_ROOM_JS must convert \\u00a0 to space", inspect.contains(".replace(/[\\u00a0\\u200b\\u200c]/g, ' ')"))

        assertFalse("observer refreshUserCache must not delete \\u00a0", observer.contains("[\\u00a0\\u00ad"))
        assertTrue("observer refreshUserCache must convert \\u00a0 to space", observer.contains(".replace(/[\\u00a0\\u200b\\u200c]/g, ' ')"))
    }

    // 5) Private chat isolation in metaSource, send, and verify scripts + senderId emission
    @Test
    fun `item5 private chat is isolated from public chat metadata, send, and verify scripts`() {
        val observer = BbbAutomationScripts.buildInstallChatObserverJs("دانشجو")
        assertTrue(observer.contains("var validGroupNode = (groupNode && container.contains(groupNode) && !isPrivateChatContainer(groupNode)) ? groupNode : null;"))
        assertTrue(observer.contains("var metaSource = (validGroupNode && !extractSenderRaw(node)) ? validGroupNode : node;"))
        assertTrue(observer.contains("senderId: senderId,"))
        assertTrue(observer.contains("senderId === activeCurrentUserId"))

        val sendJs = BbbAutomationScripts.buildSendChatMessageJs("سلام")
        assertTrue(sendJs.contains("function isPrivateEl(el)"))
        assertTrue(sendJs.contains("firstPublic('#message-input"))
        assertTrue(sendJs.contains("if (!isPrivateEl(sendCandidates[j]))"))

        val verifyJs = BbbAutomationScripts.buildVerifyChatMessageSentJs("سلام")
        assertTrue(verifyJs.contains("function isPrivateEl(el)"))
        assertTrue(verifyJs.contains("if (!isPrivateEl(inputs[k]))"))
        assertTrue(verifyJs.contains("if (isPrivateEl(msgs[i])) continue;"))
    }

    // 6) Early alarm / fire guard re-checks global/session autoJoinEnabled and LEFT_BY_USER
    @Test
    fun `item6 evaluateAlarmFireGuard blocks disabled global, disabled session, and LEFT_BY_USER`() {
        val now = 1_760_000_000_000L
        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c1",
                startTimeMillis = now + 5 * 60_000L,
                endTimeMillis = now + 90 * 60_000L,
                isServiceRunning = false,
                serverNowMillis = now,
                globalAutoJoinEnabled = false
            ) is ClassScheduler.AlarmFireGuardResult.Skip
        )
        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c1",
                startTimeMillis = now + 5 * 60_000L,
                endTimeMillis = now + 90 * 60_000L,
                isServiceRunning = false,
                serverNowMillis = now,
                sessionAutoJoinEnabled = false
            ) is ClassScheduler.AlarmFireGuardResult.Skip
        )
        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c1",
                startTimeMillis = now + 5 * 60_000L,
                endTimeMillis = now + 90 * 60_000L,
                isServiceRunning = false,
                serverNowMillis = now,
                userStatus = UserAttendanceStatus.LEFT_BY_USER
            ) is ClassScheduler.AlarmFireGuardResult.Skip
        )
        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c1",
                startTimeMillis = now + 5 * 60_000L,
                endTimeMillis = now + 90 * 60_000L,
                isServiceRunning = false,
                serverNowMillis = now,
                globalAutoJoinEnabled = true,
                sessionAutoJoinEnabled = true,
                userStatus = UserAttendanceStatus.IDLE
            ) is ClassScheduler.AlarmFireGuardResult.Proceed
        )

        val schedSrc = resolveProjectFile("app/src/main/java/com/example/scheduler/ClassScheduler.kt").readText()
        assertTrue(schedSrc.contains("globalAutoJoinEnabled = settings.autoJoinEnabled"))
        assertTrue(schedSrc.contains("sessionAutoJoinEnabled = persistedSession?.autoJoinEnabled ?: true"))
        assertTrue(schedSrc.contains("userStatus = persistedSession?.userStatus ?: UserAttendanceStatus.IDLE"))
    }

    // 7) ServerClock requires two consecutive consistent responses for >1h jumps
    @Test
    fun `item7 ServerClock ignores single outlier jump over 1h and accepts on second consistent response`() {
        val base = 1_760_000_000_000L
        val clock = ServerClock { base }

        // Initial sync +1h
        assertTrue(clock.updateFromDateHeader(formatHttpDate(base + 3_600_000L), base))
        assertEquals(3_600_000L, clock.currentOffsetMillis())

        // Single outlier jump to +4h (3h delta > 1h) -> rejected and staged
        assertFalse(clock.updateFromDateHeader(formatHttpDate(base + 4 * 3_600_000L), base))
        assertEquals(3_600_000L, clock.currentOffsetMillis())

        // Normal response clears pending outlier
        assertTrue(clock.updateFromDateHeader(formatHttpDate(base + 3_660_000L), base))
        assertEquals(3_660_000L, clock.currentOffsetMillis())

        // First jump to +4h rejected again (previous pending was cleared)
        assertFalse(clock.updateFromDateHeader(formatHttpDate(base + 4 * 3_600_000L), base))
        assertEquals(3_660_000L, clock.currentOffsetMillis())

        // Second consecutive consistent response (+4h + 30s) confirms and accepts jump
        assertTrue(clock.updateFromDateHeader(formatHttpDate(base + 4 * 3_600_000L + 30_000L), base))
        assertEquals(4 * 3_600_000L + 30_000L, clock.currentOffsetMillis())

        // Reset clears pending jump as well
        assertFalse(clock.updateFromDateHeader(formatHttpDate(base + 8 * 3_600_000L), base))
        clock.resetToDeviceClock()
        assertFalse(clock.isSynced())
        assertEquals(0L, clock.currentOffsetMillis())

        // >24h skew is still always rejected even twice
        assertFalse(clock.updateFromDateHeader(formatHttpDate(base + 26 * 3_600_000L), base))
        assertFalse(clock.updateFromDateHeader(formatHttpDate(base + 26 * 3_600_000L), base))
        assertFalse(clock.isSynced())
    }

    // 8) toggleSessionAutoJoin provides feedback and handles errors cleanly
    @Test
    fun `item8 toggleSessionAutoJoin emits feedback and wraps persistence errors`() {
        val vmSrc = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        val start = vmSrc.indexOf("fun toggleSessionAutoJoin(")
        val end = vmSrc.indexOf("fun launchRealTestRoom(")
        val body = vmSrc.substring(start, end)
        assertTrue(body.contains("try {"))
        assertTrue(body.contains("catch (e: CancellationException)"))
        assertTrue(body.contains("throw e"))
        assertTrue(body.contains("catch (e: Exception)"))
        assertTrue(body.contains("_syncState.value = SyncBannerState.Success(msg)"))
        assertTrue(body.contains("suggestViewReport = true"))
        assertTrue(body.contains("ذخیره نشد"))
    }

    // 9) logout clears credentials, cookies, sessions, flags, userDisplayName, serverClock offset, and dialogs
    @Test
    fun `item9 logoutAndClearAllData wipes session, username, clock offset, and open dialogs`() = runTest {
        val app = ApplicationProvider.getApplicationContext<LmsAssistantApp>()
        val container = app.container
        container.recordUserDisplayName("کاربر قبلی")
        container.recordLoginVerification(LmsLoginCheckState.VERIFIED)
        container.lmsClient.serverClock.restoreOffset(2 * 3_600_000L, markSynced = true)
        container.settingsStore.saveServerClockOffsetMillis(2 * 3_600_000L)

        val vmSrc = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        val start = vmSrc.indexOf("fun logoutAndClearAllData()")
        val end = vmSrc.indexOf("companion object", start)
        val body = vmSrc.substring(start, end)

        assertTrue(body.contains("container.credentialVault.clear()"))
        assertTrue(body.contains("container.lmsClient.clearSessionCookiesSafely()"))
        assertTrue(body.contains("container.repository.clearAllSessions()"))
        assertTrue(body.contains("container.repository.clearMessageFlags()"))
        assertTrue(body.contains("container.clearDiagnostic()"))
        assertTrue(body.contains("container.lmsClient.serverClock.resetToDeviceClock()"))
        assertTrue(body.contains("container.settingsStore.clearServerClockOffset()"))
        assertTrue(body.contains("_hasCredentials.value = false"))
        assertTrue(body.contains("_maskedUsername.value = null"))
        assertTrue(body.contains("_showLoginDialog.value = false"))
        assertTrue(body.contains("_showWebViewLogin.value = false"))

        // Verify clearDiagnostic removes userDisplayName and login verification
        container.clearDiagnostic()
        assertNull(container.userDisplayName.value)
        assertEquals(LmsLoginCheckState.UNKNOWN, container.loginCheckState.value)
        container.lmsClient.serverClock.resetToDeviceClock()
        container.settingsStore.clearServerClockOffset()
    }

    // 10) SSL banner with details=null renders cleanly and shows view report action
    @Test
    fun `item10 SSL error banner with null details renders cleanly and suggests viewing report`() {
        var viewedLogs = false
        var retried = false
        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SyncStatusBanner(
                        state = SyncBannerState.Error(
                            stepFa = "دریافت صفحات",
                            messageFa = LmsSessionClient.SSL_ERROR_MESSAGE_FA,
                            details = null,
                            suggestInteractiveLogin = false,
                            suggestViewReport = true
                        ),
                        onRetryClick = { retried = true },
                        onWebViewLoginClick = {},
                        onViewLogsClick = { viewedLogs = true }
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("sync_status_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText(LmsSessionClient.SSL_ERROR_MESSAGE_FA).assertIsDisplayed()
        composeTestRule.onNodeWithTag("banner_view_report_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("banner_retry_button").assertIsDisplayed().performClick()
        assertTrue(viewedLogs)
        assertTrue(retried)

        val vmSrc = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        assertTrue(vmSrc.contains("suggestViewReport = result.isSslError"))
        val sslBlockStart = vmSrc.indexOf("LmsSessionClient.PartialFailureKind.SSL ->")
        val sslBlockEnd = vmSrc.indexOf("LmsSessionClient.PartialFailureKind.SESSION_EXPIRED", sslBlockStart)
        val sslBlock = vmSrc.substring(sslBlockStart, sslBlockEnd)
        assertTrue(sslBlock.contains("suggestViewReport = true"))
    }

    // 11) SettingsScreen reflects hasActiveSession for WebView-only sessions
    @Test
    fun `item11 SettingsScreen shows active session and logout button when hasActiveSession is true without credentials`() {
        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SettingsScreen(
                        settings = AppSettings(),
                        schedulerSnapshot = SchedulerSnapshot(),
                        hasCredentials = false,
                        hasActiveSession = true,
                        maskedUsername = "علی رضایی",
                        onOperationModeChange = {},
                        onGreetingChange = {},
                        onJoinAudioChange = {},
                        onOpenLogin = {},
                        onOpenWebViewLogin = {},
                        onLogoutClearAll = {},
                        onSaveQuickComments = {},
                        onResetQuickComments = {},
                        onRequestNotificationPermission = {},
                        onOpenExactAlarmSettings = {},
                        onOpenBatterySettings = {}
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("settings_screen_list").performScrollToNode(hasTestTag("settings_logout_button"))
        composeTestRule.onNodeWithTag("settings_logout_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_screen_list").performScrollToNode(hasText("علی رضایی"))
        composeTestRule.onNodeWithText("علی رضایی").assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_screen_list").performScrollToNode(hasText("تغییر حساب"))
        composeTestRule.onNodeWithText("تغییر حساب").assertIsDisplayed()

        val activitySrc = resolveProjectFile("app/src/main/java/com/example/MainActivity.kt").readText()
        assertTrue(activitySrc.contains("hasActiveSession = hasActiveSession"))
    }

    // 12) FarewellChatCounter.countWords handles multi-space, newlines, NBSP, blank, and 500-char cap
    @Test
    fun `item12 FarewellChatCounter countWords handles whitespace variants NBSP empty and 500 cap`() {
        assertEquals(0, FarewellChatCounter.countWords(""))
        assertEquals(0, FarewellChatCounter.countWords("   \n\t\u00A0\u202F  "))
        assertEquals(2, FarewellChatCounter.countWords("خسته\u00A0نباشید"))
        assertEquals(3, FarewellChatCounter.countWords("  خسته\n\n  نباشید   \u00A0استاد  "))

        val oversized = (1..400).joinToString(" ") { "سلام" } // > 500 chars
        assertTrue(oversized.length > FarewellChatCounter.MAX_MESSAGE_LENGTH)
        val boundedCount = FarewellChatCounter.countWords(oversized)
        assertTrue("Expected bounded count <= 105 words within 500 chars, got $boundedCount", boundedCount in 90..105)

        val counter = FarewellChatCounter(initialJoinedAtMillis = 1_000L)
        val longResult = counter.onChatMessageReceived(
            messageId = "big1",
            senderId = "u1",
            senderName = "علی",
            text = "خسته نباشید " + "ا".repeat(FarewellChatCounter.MAX_MESSAGE_LENGTH),
            receivedAtMillis = 2_000L,
            isSelf = false,
            isInstructor = false
        )
        assertTrue(longResult is FarewellTriggerDecision.Ignored)
    }

    // 13) SocketException is mapped cleanly and classified as transient retryable error
    @Test
    fun `item13 SocketException maps to clear Persian retryable error and transient network kind`() {
        val mapped = LmsSessionClient.mapNetworkException("همگام‌سازی", SocketException("Connection reset"))
        assertFalse(mapped.isSslError)
        assertEquals(LmsSessionClient.SOCKET_ERROR_MESSAGE_FA, mapped.messageFa)
        assertTrue(mapped.diagnosticSummary.contains("SocketException"))
        assertTrue(LmsSessionClient.shouldAutoRetry(mapped))

        val partial = TwoSourceMergeResult.PartialFailure(
            failedSourceFa = "تقویم/امروز",
            reasonFa = LmsSessionClient.SOCKET_ERROR_MESSAGE_FA,
            diagnosticSummary = "SocketException: Software caused connection abort"
        )
        assertEquals(
            LmsSessionClient.PartialFailureKind.TRANSIENT_NETWORK,
            LmsSessionClient.classifyPartialFailure(partial)
        )
    }

    // 14) Summary strings use Persian digits (۰-۹) and no Latin digits
    @Test
    fun `item14 summaries display Persian digits instead of Latin digits`() {
        val latinDigitRegex = Regex("[0-9]")

        val gAuto = GreetingSettings(mode = ChatMessageMode.AUTO, autoWindowMinutes = 15).summaryFa()
        assertTrue(gAuto.contains("۱۵"))
        assertFalse("Expected no Latin digits in: $gAuto", latinDigitRegex.containsMatchIn(gAuto))

        val fAuto = FarewellSettings(mode = ChatMessageMode.AUTO, requiredDistinctSenders = 4, windowSeconds = 90).summaryFa()
        assertTrue(fAuto.contains("۴") && fAuto.contains("۹۰"))
        assertFalse("Expected no Latin digits in: $fAuto", latinDigitRegex.containsMatchIn(fAuto))

        val fConfirm = FarewellSettings(mode = ChatMessageMode.CONFIRM, requiredDistinctSenders = 3, windowSeconds = 60).summaryFa()
        assertTrue(fConfirm.contains("۳") && fConfirm.contains("۶۰"))
        assertFalse("Expected no Latin digits in: $fConfirm", latinDigitRegex.containsMatchIn(fConfirm))
    }

    // 15) CONFIRM reason text matches explicit CONFIRM mode vs post-auto-window fallback
    @Test
    fun `item15 ChatTimePolicy greeting CONFIRM reason matches actual mode`() {
        val now = 1_760_000_000_000L
        val clock = ServerClock { now }.apply { restoreOffset(0L, markSynced = true) }
        val session = ClassSession(
            id = "s1",
            title = "ریاضی",
            startTimeMillis = now - 2 * 60_000L, // only 2 min after start (within 10m window)
            endTimeMillis = now + 90 * 60_000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/aaaa1111bbbb2222cccc3333dddd4444/1"
        )

        val explicitConfirm = ChatTimePolicy.evaluateGreeting(
            session = session,
            settings = GreetingSettings(mode = ChatMessageMode.CONFIRM, autoWindowMinutes = 10),
            serverClock = clock,
            deviceNowMillis = now
        ) as com.example.domain.TimeAwareChatAction.RequestConfirmation
        assertTrue(explicitConfirm.reason.contains("با تأیید"))
        assertFalse(explicitConfirm.reason.contains("پایان"))

        val lateSession = session.copy(startTimeMillis = now - 15 * 60_000L)
        val lateFallbackConfirm = ChatTimePolicy.evaluateGreeting(
            session = lateSession,
            settings = GreetingSettings(mode = ChatMessageMode.AUTO, autoWindowMinutes = 10, lateMode = ChatMessageMode.CONFIRM),
            serverClock = clock,
            deviceNowMillis = now
        ) as com.example.domain.TimeAwareChatAction.RequestConfirmation
        assertTrue(lateFallbackConfirm.reason.contains("۱۰ دقیقه"))
        assertNotEquals(explicitConfirm.reason, lateFallbackConfirm.reason)
    }
}
