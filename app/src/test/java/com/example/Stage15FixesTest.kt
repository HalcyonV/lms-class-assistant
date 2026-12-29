package com.example

import com.example.domain.ChatMessageMode
import com.example.domain.ChatTimePolicy
import com.example.domain.ClassSession
import com.example.domain.GreetingSettings
import com.example.domain.ServerClock
import com.example.domain.TimeAwareChatAction
import com.example.session.BbbAutomationScripts
import com.example.session.BbbRoomInspection
import com.example.session.SessionStage4Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage15FixesTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Test
    fun `INSPECT_BBB_ROOM_JS reports sessionDetailsOpen and BbbRoomInspection parses it with false default`() {
        val inspectJs = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        assertTrue(inspectJs.contains("sessionDetailsOpen: sessionDetailsOpen"))

        assertFalse(BbbRoomInspection.fromJson("{}").sessionDetailsOpen)
        assertFalse(BbbRoomInspection.fromJson("""{"sessionDetailsOpen":false}""").sessionDetailsOpen)
        assertTrue(BbbRoomInspection.fromJson("""{"sessionDetailsOpen":true}""").sessionDetailsOpen)
    }

    @Test
    fun `CLOSE_CHAT_PANEL_JS supports real hide and drawer buttons enforces visibility and forbids dangerous controls`() {
        val closeJs = BbbAutomationScripts.CLOSE_CHAT_PANEL_JS
        assertTrue(closeJs.contains("پنهان‌سازی گپ عمومی"))
        assertTrue(closeJs.contains("""[data-test="toggleUserList"]"""))
        assertTrue(closeJs.contains("'modal_blocking'"))
        assertTrue(closeJs.contains("'clicked_hide_chat'"))
        assertTrue(closeJs.contains("'clicked_close_drawer'"))
        assertTrue(closeJs.contains("'already_closed'"))
        assertTrue(closeJs.contains("'not_found'"))
        assertTrue(closeJs.contains("isElementVisible("))
        assertTrue(closeJs.contains("document.querySelectorAll("))

        val forbiddenTokens = listOf(
            "closemodal",
            "audiomodal",
            "sessiondetailsmodal",
            "leavemeetingdropdown",
            "directlogoutbutton",
            "endmeetingbutton",
            "microphonebtn",
            "joinvideo",
            "raisehandbtn",
            "reactionsbutton"
        )
        forbiddenTokens.forEach { token ->
            assertTrue("CLOSE_CHAT_PANEL_JS must forbid '$token'", closeJs.contains(token))
        }
    }

    @Test
    fun `OPEN_CHAT_PANEL_JS keeps hide chat forbidden uses querySelectorAll for drawer and verify script checks visibility`() {
        val openJs = BbbAutomationScripts.OPEN_CHAT_PANEL_JS
        assertTrue(openJs.contains("پنهان‌سازی گپ عمومی"))
        assertTrue(openJs.contains("document.querySelectorAll(drawerSelectors["))
        assertTrue(openJs.contains("forbidden(drLbl)"))

        val verifyJs = BbbAutomationScripts.buildVerifyChatMessageSentJs("سلام")
        assertTrue(verifyJs.contains("function isElementVisible("))
        assertTrue(verifyJs.contains("if (!isElementVisible(el)) continue;"))
    }

    @Test
    fun `shouldAutoOpenChatPanel respects sessionDetailsDismissInFlight and allows auto-open when greeting is suppressed or confirm`() {
        val serverClock = ServerClock()
        val now = 1_700_000_000_000L
        serverClock.restoreOffset(savedOffsetMillis = 0L, markSynced = true)
        val session = ClassSession(
            id = "c1",
            title = "کلاس نمونه",
            startTimeMillis = now,
            endTimeMillis = now + 90 * 60_000L,
            joinUrl = "https://vc141.ui.ac.ir/html5client/"
        )

        val offAction = ChatTimePolicy.evaluateGreeting(
            session = session,
            settings = GreetingSettings(mode = ChatMessageMode.OFF),
            serverClock = serverClock,
            alreadySent = false,
            deviceNowMillis = now
        )
        assertTrue(offAction is TimeAwareChatAction.Suppressed)
        assertFalse(offAction is TimeAwareChatAction.AutoSend)

        val confirmAction = ChatTimePolicy.evaluateGreeting(
            session = session,
            settings = GreetingSettings(mode = ChatMessageMode.CONFIRM),
            serverClock = serverClock,
            alreadySent = false,
            deviceNowMillis = now
        )
        assertTrue(confirmAction is TimeAwareChatAction.RequestConfirmation)
        assertFalse(confirmAction is TimeAwareChatAction.AutoSend)

        val lateAction = ChatTimePolicy.evaluateGreeting(
            session = session,
            settings = GreetingSettings(mode = ChatMessageMode.AUTO, autoWindowMinutes = 10, lateMode = ChatMessageMode.CONFIRM),
            serverClock = serverClock,
            alreadySent = false,
            deviceNowMillis = now + 15 * 60_000L
        )
        assertTrue(lateAction is TimeAwareChatAction.RequestConfirmation)
        assertFalse(lateAction is TimeAwareChatAction.AutoSend)

        // With greeting not AutoSend and farewell AUTO, chat panel must auto-open unless modal dismiss is in flight
        assertTrue(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = true,
                modalBlocking = false,
                chatPanelOpeningInFlight = false,
                sessionDetailsDismissInFlight = false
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
                chatPanelOpeningInFlight = false,
                sessionDetailsDismissInFlight = true
            )
        )
    }

    @Test
    fun `default greeting settings with synced ServerClock and startTimeMillis equal to serverNow returns AutoSend`() {
        val serverClock = ServerClock()
        val deviceNow = 1_700_000_000_000L
        val serverNow = deviceNow + 60 * 60_000L
        serverClock.restoreOffset(savedOffsetMillis = serverNow - deviceNow, markSynced = true)

        val session = ClassSession(
            id = "ui_lms_testroom",
            title = "اتاق تست واقعی",
            startTimeMillis = serverNow,
            endTimeMillis = serverNow + 90 * 60_000L,
            joinUrl = "https://lms3.ui.ac.ir/test"
        )
        val defaults = GreetingSettings()
        assertEquals(ChatMessageMode.AUTO, defaults.mode)
        assertEquals(10, defaults.autoWindowMinutes)
        assertEquals(ChatMessageMode.CONFIRM, defaults.lateMode)

        val action = ChatTimePolicy.evaluateGreeting(
            session = session,
            settings = defaults,
            serverClock = serverClock,
            alreadySent = false,
            deviceNowMillis = deviceNow
        )
        assertTrue("Expected AutoSend for synced testroom startTime, got $action", action is TimeAwareChatAction.AutoSend)
    }

    @Test
    fun `SessionActivity and MainViewModel wire v1_5 modal guard testroom clock toggle error mapping and logs`() {
        val sessionSrc = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        assertTrue(sessionSrc.contains("if (inspection.inMeeting && audioReadyForModalDismiss && inspection.sessionDetailsOpen && !sessionDetailsDismissInFlight)"))
        assertTrue(sessionSrc.contains("val willAutoSendGreetingThisTick = canSendGreetingNow && ("))
        assertTrue(sessionSrc.contains("} else if (!willAutoSendGreetingThisTick && SessionStage4Rules.shouldAutoOpenChatPanel("))
        assertTrue(sessionSrc.contains("sessionDetailsDismissInFlight = sessionDetailsDismissInFlight"))
        assertTrue(sessionSrc.contains("private fun isAnyTestSession(): Boolean = isWakeTestSession() || classId == \"ui_lms_testroom\""))
        assertTrue(sessionSrc.contains("private fun logGreetingGuardOnce(key: String, category: LogCategory, message: String)"))
        assertTrue(sessionSrc.contains("private suspend fun closeMobileChatPanelDetailed(wv: WebView): String"))
        assertTrue(sessionSrc.contains("پنل گپ بسته شد"))
        assertTrue(sessionSrc.contains("پنل گپ باز شد"))
        assertTrue(sessionSrc.contains("if (classId == \"ui_lms_testroom\")"))
        assertTrue(sessionSrc.contains("startTimeMillis = unifiedNowMillis()"))
        assertTrue(sessionSrc.contains("\"modal_blocking\" -> \"ابتدا پنجره باز روی صفحه را ببندید\""))
        assertTrue(sessionSrc.contains("\"chat_input_disabled\", \"input_disabled\" -> \"ورودی گپ هنوز فعال نیست\""))
        assertTrue(sessionSrc.contains("isCollapsed = isHeaderCollapsed"))
        assertTrue(sessionSrc.contains("isChatOpen = isChatOpen"))
        assertTrue(sessionSrc.contains("showFitSlideButton = false"))

        val vmSrc = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        assertTrue(vmSrc.contains("startTimeMillis = container.lmsClient.serverClock.adjustedNowMillis(),"))
    }

    @Test
    fun `buildConfig version matches 1_5 and versionCode 19`() {
        assertEquals("1.5", BuildConfig.VERSION_NAME)
        assertEquals(19, BuildConfig.VERSION_CODE)
    }
}
