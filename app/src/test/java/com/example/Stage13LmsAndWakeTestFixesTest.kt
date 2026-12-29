package com.example

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import com.example.domain.AppSettings
import com.example.domain.ChatMessageMode
import com.example.domain.GreetingSettings
import com.example.domain.OperationMode
import com.example.domain.PersianTextUtils
import com.example.domain.SchedulerSnapshot
import com.example.scheduler.ClassScheduler
import com.example.scheduler.WakeTestStatus
import com.example.service.ClassAssistantService
import com.example.session.BbbAutomationScripts
import com.example.session.BbbRoomInspection
import com.example.session.SessionStage4Rules
import com.example.ui.GreetingSettingsCard
import com.example.ui.SettingsScreen
import com.example.ui.theme.UiLmsAssistantTheme
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Stage13LmsAndWakeTestFixesTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun projectRoot(): File {
        var dir = File(".").absoluteFile
        repeat(5) {
            if (File(dir, "docs/version.json").exists()) return dir
            dir = dir.parentFile ?: return dir
        }
        return File(".").absoluteFile
    }

    private fun readSource(relativePath: String): String =
        File(projectRoot(), relativePath).readText()

    // --- Item 0: Persian text normalization ---
    @Test
    fun `item0 PersianTextUtils strips diacritics hamza-on-yeh and normalizes Arabic letters`() {
        assertEquals(
            PersianTextUtils.normalizePersianForMatch("نحوه پیوستن به صدا را انتخاب کنید"),
            PersianTextUtils.normalizePersianForMatch("نحوه\u0654 پیوستن به صدا را انتخاب کنید")
        )
        assertEquals(
            PersianTextUtils.normalizePersianForMatch("اندازه متناسب با عرض صفحه"),
            PersianTextUtils.normalizePersianForMatch("ارائه اندازه\u0654 متناسب با عرض صفحه").removePrefix("ارائه ")
        )
        assertEquals(
            PersianTextUtils.normalizePersianForMatch("کلاس اونلاین یزد مدرسه"),
            PersianTextUtils.normalizePersianForMatch("كَلَاسُ أونلاين يَزْد مَدرسَة")
        )
        assertTrue(
            PersianTextUtils.matchesNormalized(
                haystack = "نحوه\u0654 پيوستن به صدا را انتخاب كنيد",
                needle = "نحوه پیوستن به صدا"
            )
        )
        assertTrue(
            PersianTextUtils.matchesNormalized(
                haystack = "در\u064e حالِ اتِّصال به صِدا",
                needle = "در حال اتصال به صدا"
            )
        )
        assertTrue(
            PersianTextUtils.matchesNormalized(
                haystack = "جامعَة اصفهان",
                needle = "جامعه اصفهان"
            )
        )
    }

    @Test
    fun `item0 all LMS automation scripts embed consistent Persian normalization`() {
        val scripts = listOf(
            "INSPECT_BBB_ROOM_JS" to BbbAutomationScripts.INSPECT_BBB_ROOM_JS,
            "TRY_JOIN_LISTEN_ONLY_JS" to BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS,
            "OPEN_CHAT_PANEL_JS" to BbbAutomationScripts.OPEN_CHAT_PANEL_JS,
            "DISMISS_SESSION_DETAILS_MODAL_JS" to BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS,
            "IS_SESSION_DETAILS_MODAL_OPEN_JS" to BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS,
            "CHECK_CHAT_READY_JS" to BbbAutomationScripts.CHECK_CHAT_READY_JS,
            "FIT_SLIDE_TO_SCREEN_JS" to BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS
        )
        scripts.forEach { (name, js) ->
            assertTrue("$name must define normText", js.contains("function normText(s)"))
            assertTrue("$name must map Arabic yeh", js.contains(".replace(/[يىے]/g, 'ی')"))
            assertTrue("$name must map Arabic kaf", js.contains(".replace(/ك/g, 'ک')"))
            assertTrue("$name must map teh marbuta", js.contains(".replace(/ة/g, 'ه')"))
            assertTrue(
                "$name must strip diacritics including U+0654",
                js.contains("\\u0610-\\u061a\\u064b-\\u065f\\u0670\\u06d6-\\u06ed")
            )
        }
    }

    // --- Item 1: panel_closed, exact LMS selectors, modal_blocking, guards, MAX_GREETING_ATTEMPTS=4 ---
    @Test
    fun `item1 BbbRoomInspection parses modalBlocking with safe default`() {
        assertFalse(BbbRoomInspection.fromJson("{}").modalBlocking)
        assertTrue(BbbRoomInspection.fromJson("{\"modalBlocking\":true}").modalBlocking)
        assertFalse(BbbRoomInspection.fromJson("{\"modalBlocking\":false}").modalBlocking)
    }

    @Test
    fun `item1 OPEN_CHAT_PANEL_JS matches exact LMS elements and excludes private chat and close button`() {
        val js = BbbAutomationScripts.OPEN_CHAT_PANEL_JS
        assertTrue(js.contains("تغییر وضعیت نمایش کاربران و پیام‌ها"))
        assertTrue(js.contains("گپ عمومی"))
        assertTrue(js.contains("گپ خصوصی"))
        assertTrue(js.contains("isPrivateChatEl"))
        assertTrue(js.contains("modal_blocking"))
        assertTrue(js.contains("drawer_already_open"))
        assertTrue(js.contains("پنهان‌سازی گپ عمومی"))
        assertTrue(js.contains("ورودی پیام برای گپ گپ عمومی"))
        assertTrue(js.contains("پیام گپ عمومی"))
        assertTrue(BbbAutomationScripts.buildSendChatMessageJs("سلام").contains("ارسال پیام"))
        assertTrue(BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS.contains("ارائه اندازهٔ متناسب با عرض صفحه"))
        assertTrue(BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS.contains("بستن جزئیات جلسه"))
    }

    @Test
    fun `item1 shouldAutoOpenChatPanel and canAttemptGreeting enforce modal audio guard and max 4 attempts`() {
        assertEquals(4, SessionStage4Rules.MAX_GREETING_ATTEMPTS)

        assertFalse(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = true,
                modalBlocking = true,
                chatPanelOpeningInFlight = false
            )
        )
        assertFalse(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = true,
                modalBlocking = false,
                chatPanelOpeningInFlight = true
            )
        )
        assertTrue(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = true,
                modalBlocking = false,
                chatPanelOpeningInFlight = false
            )
        )

        // Greeting blocked while modal open, audio not ready, or after 4 attempts
        assertFalse(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = true,
                audioReady = true,
                greetingAttempts = 0,
                lastAttemptMillis = 0L,
                nowMillis = 20_000L
            )
        )
        assertFalse(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = false,
                audioReady = false,
                greetingAttempts = 0,
                lastAttemptMillis = 0L,
                nowMillis = 20_000L
            )
        )
        assertFalse(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = false,
                audioReady = true,
                greetingAttempts = 4,
                lastAttemptMillis = 0L,
                nowMillis = 20_000L
            )
        )
        assertFalse(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = false,
                audioReady = true,
                greetingAttempts = 1,
                lastAttemptMillis = 15_000L,
                nowMillis = 20_000L
            )
        )
        assertTrue(
            SessionStage4Rules.canAttemptGreeting(
                alreadySent = false,
                chatSendInFlight = false,
                modalBlocking = false,
                audioReady = true,
                greetingAttempts = 3,
                lastAttemptMillis = 10_000L,
                nowMillis = 18_000L
            )
        )
    }

    @Test
    fun `item1 SessionActivity guards re-entry and sets chatPanelAutoOpenedOnce only on success`() {
        val src = readSource("app/src/main/java/com/example/session/SessionActivity.kt")
        assertTrue(src.contains("private var chatPanelOpeningInFlight = false"))
        assertTrue(src.contains("if (chatPanelOpeningInFlight) return false"))
        assertTrue(src.contains("if (chatPanelOpeningInFlight) return \"opening_in_flight\""))
        assertTrue(src.contains("ensureMobileChatPanelOpenDetailed(wv, markAutoOpenedOnSuccess = true)"))
        assertFalse(
            "Must not prematurely set chatPanelAutoOpenedOnce before opening succeeds",
            src.contains("if (allowAutoOpen) chatPanelAutoOpenedOnce = true")
        )
    }

    // --- Item 2: Audio connecting / connected / forbidden controls / 8s spacing / max 6 ---
    @Test
    fun `item2 audio scripts contain exact LMS strings and forbid destructive or mic buttons`() {
        val inspect = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        val join = BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS

        assertTrue(inspect.contains("درحال اتصال به صدا"))
        assertTrue(inspect.contains("شما با موفقیت به صدا متصل شدید"))
        assertTrue(inspect.contains("تغییر دستگاه صوتی"))
        assertTrue(inspect.contains("leaveListenOnly"))
        assertTrue(inspect.contains("نحوهٔ پیوستن به صدا را انتخاب کنید"))
        assertTrue(inspect.contains("فعالسازی صدا"))

        assertTrue(join.contains("درحال اتصال به صدا"))
        assertTrue(join.contains("شما با موفقیت به صدا متصل شدید"))
        assertTrue(join.contains("نحوهٔ پیوستن به صدا را انتخاب کنید"))
        assertTrue(join.contains("تنها شنونده"))
        assertTrue(join.contains("بستن پیوستن به صدا"))
        assertTrue(join.contains("فعالسازی صدا"))
        assertTrue(join.contains("تغییر دستگاه صوتی"))
        assertTrue(join.contains("'connecting'"))
        assertTrue(join.contains("'already_connected'"))
    }

    @Test
    fun `item2 shouldClickAudio enforces no-click during connecting and connected plus 8s interval and 6 max`() {
        assertEquals(8_000L, SessionStage4Rules.AUDIO_CLICK_MIN_INTERVAL_MILLIS)
        assertEquals(6, SessionStage4Rules.MAX_AUDIO_CLICK_ATTEMPTS)

        assertFalse(SessionStage4Rules.shouldClickAudio("connecting", 0, 0L, 10_000L))
        assertFalse(SessionStage4Rules.shouldClickAudio("connected_listen_only", 0, 0L, 10_000L))
        assertFalse(SessionStage4Rules.shouldClickAudio("modal_open", 1, 10_000L, 17_999L))
        assertTrue(SessionStage4Rules.shouldClickAudio("modal_open", 1, 10_000L, 18_000L))
        assertFalse(SessionStage4Rules.shouldClickAudio("disconnected", 6, 0L, 50_000L))
        assertTrue(SessionStage4Rules.shouldClickAudio("disconnected", 5, 0L, 50_000L))
    }

    // --- Item 3: BBB loading timer reset, offline pause/resume, single 30s reload, 80s timeout ---
    @Test
    fun `item3 BBB loading rules exclude offline time reload once at 30s and timeout at 80s`() {
        assertEquals(30_000L, SessionStage4Rules.BBB_EMPTY_RELOAD_MILLIS)
        assertEquals(80_000L, SessionStage4Rules.BBB_LOADING_TIMEOUT_MILLIS)

        // Started at 1000, now 51000 (50s raw), paused 25s earlier -> 25s effective
        assertEquals(
            25_000L,
            SessionStage4Rules.effectiveElapsedMillis(
                startedAtMillis = 1_000L,
                nowMillis = 51_000L,
                totalPausedMillis = 25_000L,
                pausedSinceMillis = 0L
            )
        )
        // Currently offline since 31000 -> ongoing 20s excluded too
        assertEquals(
            5_000L,
            SessionStage4Rules.effectiveElapsedMillis(
                startedAtMillis = 1_000L,
                nowMillis = 51_000L,
                totalPausedMillis = 25_000L,
                pausedSinceMillis = 31_000L
            )
        )

        assertFalse(SessionStage4Rules.shouldReloadEmptyInteractiveBbb(29_999L, "interactive", 1, false))
        assertTrue(SessionStage4Rules.shouldReloadEmptyInteractiveBbb(30_000L, "interactive", 1, false))
        assertTrue(SessionStage4Rules.shouldReloadEmptyInteractiveBbb(30_000L, "interactive", 0, false))
        assertFalse(SessionStage4Rules.shouldReloadEmptyInteractiveBbb(30_000L, "interactive", 1, true))
        assertFalse(SessionStage4Rules.shouldReloadEmptyInteractiveBbb(30_000L, "interactive", 2, false))
        assertFalse(SessionStage4Rules.shouldReloadEmptyInteractiveBbb(30_000L, "complete", 0, false))

        val src = readSource("app/src/main/java/com/example/session/SessionActivity.kt")
        assertTrue(src.contains("if (!bbbTimerResetOnFirstUrl)"))
        assertTrue(src.contains("bbbEmptyReloadDone = true"))
        assertTrue(src.contains("wv.reload()"))
        assertTrue(src.contains("effectiveLoadElapsed >= SessionStage4Rules.BBB_LOADING_TIMEOUT_MILLIS"))
    }

    // --- Item 4: Duplicate settings writes prevented in ViewModel & UI ---
    @Test
    fun `item4 MainViewModel guards every settings setter against redundant writes`() {
        val src = readSource("app/src/main/java/com/example/ui/MainViewModel.kt")
        assertTrue(src.contains("if (current.operationMode == mode) return@launch"))
        assertTrue(src.contains("if (current.greetingEnabled == enabled &&"))
        assertTrue(src.contains("if (current.greetingSettings.mode == mode &&"))
        assertTrue(src.contains("if (current.greetingSettings.sanitizedMessageText == cleaned) return@launch"))
        assertTrue(src.contains("if (current.greetingSettings.sanitizedAutoWindowMinutes == snapped) return@launch"))
        assertTrue(src.contains("if (current.greetingSettings.lateMode == safeLateMode) return@launch"))
        assertTrue(src.contains("if (current.farewellSettings.mode == mode) return@launch"))
        assertTrue(src.contains("current.farewellSettings.sanitizedMessageText == settings.sanitizedMessageText"))
        assertTrue(src.contains("current.farewellSettings.sanitizedRequiredDistinctSenders == settings.sanitizedRequiredDistinctSenders"))
        assertTrue(src.contains("current.farewellSettings.sanitizedWindowSeconds == settings.sanitizedWindowSeconds"))
        assertTrue(src.contains("if (current.joinAudioEnabled == enabled) return@launch"))
        assertTrue(src.contains("if (current.confirmBeforeQuickComment == enabled) return@launch"))
    }

    @Test
    fun `item4 tapping already-selected OperationMode in SettingsScreen does not invoke callback`() {
        var modeChanges = 0
        var lastMode: OperationMode? = null

        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SettingsScreen(
                        settings = AppSettings(operationMode = OperationMode.FULL_AUTO),
                        schedulerSnapshot = SchedulerSnapshot(),
                        hasCredentials = false,
                        maskedUsername = null,
                        onOperationModeChange = {
                            modeChanges++
                            lastMode = it
                        },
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
        composeTestRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("mode_option_full_auto"))
        composeTestRule.onNodeWithTag("mode_option_full_auto").performClick()
        assertEquals(0, modeChanges)

        composeTestRule.onNodeWithTag("settings_screen_list")
            .performScrollToNode(hasTestTag("mode_option_manual_auto_chat"))
        composeTestRule.onNodeWithTag("mode_option_manual_auto_chat").performClick()
        assertEquals(1, modeChanges)
        assertEquals(OperationMode.MANUAL_AUTO_CHAT, lastMode)
    }

    @Test
    fun `item4 tapping already-selected greeting mode and late mode does not invoke callback`() {
        var greetingModeChanges = 0
        var lateModeChanges = 0

        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    GreetingSettingsCard(
                        settings = GreetingSettings(
                            mode = ChatMessageMode.AUTO,
                            lateMode = ChatMessageMode.OFF
                        ),
                        onModeChange = { greetingModeChanges++ },
                        onMessageSave = {},
                        onLateModeChange = { lateModeChanges++ }
                    )
                }
            }
        }
        composeTestRule.onNodeWithTag("greeting_mode_auto").performClick()
        composeTestRule.onNodeWithTag("greeting_late_mode_off").performClick()
        assertEquals(0, greetingModeChanges)
        assertEquals(0, lateModeChanges)
    }

    // --- Item 5: Wake-test outcome recording ---
    @Test
    fun `item5 tryRecordWakeTestOutcome rejects mismatched runId duplicate FIRED and terminal overwrite`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val scheduled = ClassScheduler.scheduleWakeUpTest(context)
        assertTrue(scheduled.runId.isNotBlank())

        // Wrong runId rejected
        assertFalse(
            ClassScheduler.tryRecordWakeTestOutcome(
                context = context,
                runId = "wrong-run-id",
                status = WakeTestStatus.FIRED,
                detailFa = "stale"
            )
        )
        assertEquals(WakeTestStatus.SCHEDULED, ClassScheduler.refreshWakeTestSnapshot(context).status)

        // First FIRED accepted, duplicate FIRED rejected
        assertTrue(
            ClassScheduler.tryRecordWakeTestOutcome(
                context = context,
                runId = scheduled.runId,
                status = WakeTestStatus.FIRED,
                detailFa = "fired once"
            )
        )
        assertFalse(
            ClassScheduler.tryRecordWakeTestOutcome(
                context = context,
                runId = scheduled.runId,
                status = WakeTestStatus.FIRED,
                detailFa = "fired twice"
            )
        )

        // Terminal SUCCEEDED wins and cannot be overwritten by FAILED
        assertTrue(
            ClassScheduler.tryRecordWakeTestOutcome(
                context = context,
                runId = scheduled.runId,
                status = WakeTestStatus.SUCCEEDED,
                detailFa = "success"
            )
        )
        assertFalse(
            ClassScheduler.tryRecordWakeTestOutcome(
                context = context,
                runId = scheduled.runId,
                status = WakeTestStatus.FAILED,
                detailFa = "late fail"
            )
        )
        val snap = ClassScheduler.refreshWakeTestSnapshot(context)
        assertEquals(WakeTestStatus.SUCCEEDED, snap.status)
        assertEquals("success", snap.detailFa)

        // Verify concurrent writers produce exactly one accepted terminal outcome
        val raceRun = ClassScheduler.scheduleWakeUpTest(context)
        val latch = CountDownLatch(1)
        val wins = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool(2)
        val f1 = pool.submit {
            latch.await()
            if (ClassScheduler.tryRecordWakeTestOutcome(context, raceRun.runId, WakeTestStatus.SUCCEEDED, "win-1")) {
                wins.incrementAndGet()
            }
        }
        val f2 = pool.submit {
            latch.await()
            if (ClassScheduler.tryRecordWakeTestOutcome(context, raceRun.runId, WakeTestStatus.FAILED, "win-2")) {
                wins.incrementAndGet()
            }
        }
        latch.countDown()
        f1.get()
        f2.get()
        pool.shutdown()
        assertEquals(1, wins.get())
        assertTrue(ClassScheduler.isTerminalWakeTestStatus(ClassScheduler.refreshWakeTestSnapshot(context).status))

        // Service forwards EXTRA_WAKE_TEST_RUN_ID
        val openIntent = ClassAssistantService.buildSessionOpenIntent(
            context = context,
            classId = ClassScheduler.WAKE_TEST_CLASS_ID,
            classTitle = ClassScheduler.WAKE_TEST_TITLE,
            joinUrl = "https://lms3.ui.ac.ir/test",
            startTimeMillis = 0L,
            endTimeMillis = 0L,
            isManualMode = false,
            wakeTestRunId = raceRun.runId
        )
        assertEquals(raceRun.runId, openIntent.getStringExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID))

        // 65s timeout & exhaustion rule
        assertEquals(65_000L, SessionStage4Rules.WAKE_TEST_TIMEOUT_MILLIS)
        assertFalse(SessionStage4Rules.shouldRecordWakeTestTimeoutFailure(1_000L, 65_999L, false, false))
        assertTrue(SessionStage4Rules.shouldRecordWakeTestTimeoutFailure(1_000L, 66_000L, false, false))
        assertTrue(SessionStage4Rules.shouldRecordWakeTestTimeoutFailure(1_000L, 10_000L, true, false))
        assertTrue(SessionStage4Rules.shouldRecordWakeTestTimeoutFailure(1_000L, 10_000L, false, true))

        // SessionActivity.onDestroy records only when isFinishing
        val sessionSrc = readSource("app/src/main/java/com/example/session/SessionActivity.kt")
        assertTrue(sessionSrc.contains("if (isFinishing &&"))
        assertTrue(sessionSrc.contains("isWakeTestSession() &&"))

        ClassScheduler.cancelWakeUpTest(context)
    }

    // --- Item 6: Version 1.5 / versionCode 19 & unchanged v1.0.0 tag/links ---
    @Test
    fun `item6 version bumped to 1_5 code 19 consistently while keeping v1_0_0 tag and README rule`() {
        assertEquals("1.5", BuildConfig.VERSION_NAME)
        assertEquals(19, BuildConfig.VERSION_CODE)

        val versionJson = JSONObject(File(projectRoot(), "docs/version.json").readText())
        assertEquals(
            setOf("versionCode", "versionName", "minSupportedVersionCode", "downloadUrl"),
            versionJson.keys().asSequence().toSet()
        )
        assertEquals(19, versionJson.getInt("versionCode"))
        assertEquals("1.5", versionJson.getString("versionName"))
        assertEquals(1, versionJson.getInt("minSupportedVersionCode"))
        assertEquals("https://halcyonv.github.io/lms-class-assistant/", versionJson.getString("downloadUrl"))

        val html = File(projectRoot(), "docs/index.html").readText()
        assertTrue(html.contains("نسخه فعلی: 1.5"))
        assertTrue(html.contains("releases/download/v1.0.0/lms-assistant.apk"))
        assertTrue(html.contains("releases/tag/v1.0.0"))
        assertFalse(html.contains("v1.5"))

        val readme = File(projectRoot(), "README.md").readText()
        assertNotNull(readme)
        assertTrue(readme.contains("نیمکت"))
        assertTrue(readme.lines().any { it.trim() == "1.5" })
        assertTrue(readme.contains("## Versioning Rule"))
    }
}
