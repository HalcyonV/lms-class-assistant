package com.example.session

import com.example.domain.ChatMessageMode
import com.example.domain.ChatTimePolicy
import com.example.domain.ClassSession
import com.example.domain.GreetingSettings
import com.example.domain.LateGreetingMode
import com.example.domain.ServerClock
import com.example.domain.TimeAwareChatAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SessionV15FixesTest {

    @Test
    fun inspectJs_exposesSessionDetailsOpen() {
        val js = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        assertTrue(js.contains("sessionDetailsOpen: sessionDetailsOpen"))
    }

    @Test
    fun roomInspectionFromJson_parsesSessionDetailsOpen_andDefaultsToFalse() {
        assertFalse(BbbRoomInspection().sessionDetailsOpen)
        assertFalse(BbbRoomInspection.fromJson(null).sessionDetailsOpen)
        assertFalse(BbbRoomInspection.fromJson("").sessionDetailsOpen)
        assertFalse(BbbRoomInspection.fromJson("{}").sessionDetailsOpen)
        assertFalse(BbbRoomInspection.fromJson("""{"inMeeting":true}""").sessionDetailsOpen)
        assertFalse(BbbRoomInspection.fromJson("""{"sessionDetailsOpen":false}""").sessionDetailsOpen)

        val open = BbbRoomInspection.fromJson("""{"inMeeting":true,"modalBlocking":true,"sessionDetailsOpen":true}""")
        assertTrue(open.inMeeting)
        assertTrue(open.modalBlocking)
        assertTrue(open.sessionDetailsOpen)
    }

    @Test
    fun closeChatPanelJs_targetsHidePublicChatAndDrawerToggle() {
        val js = BbbAutomationScripts.CLOSE_CHAT_PANEL_JS
        assertTrue(js.contains("پنهان‌سازی گپ عمومی"))
        assertTrue(js.contains("[data-test=\"toggleUserList\"]"))
        assertTrue(js.contains("'modal_blocking'"))
        assertTrue(js.contains("'already_closed'"))
        assertTrue(js.contains("isElementVisible"))
        assertTrue(js.contains("querySelectorAll"))
    }

    @Test
    fun closeChatPanelJs_forbidsDangerousButtons() {
        val js = BbbAutomationScripts.CLOSE_CHAT_PANEL_JS
        assertTrue(js.contains("'closemodal'"))
        assertTrue(js.contains("'audiomodal'"))
        assertTrue(js.contains("'sessiondetailsmodal'"))
        assertTrue(js.contains("'leavemeetingdropdown'"))
        assertTrue(js.contains("'directlogoutbutton'"))
        assertTrue(js.contains("'endmeetingbutton'"))
        assertTrue(js.contains("'microphonebtn'"))
        assertTrue(js.contains("'joinvideo'"))
    }

    @Test
    fun openChatPanelJs_stillForbidsHidePublicChat() {
        val js = BbbAutomationScripts.OPEN_CHAT_PANEL_JS
        assertTrue(js.contains("پنهان‌سازی گپ عمومی"))
        assertTrue(js.contains("querySelectorAll"))
    }

    @Test
    fun verifyChatMessageSentJs_checksInputVisibility() {
        val js = BbbAutomationScripts.buildVerifyChatMessageSentJs("سلام استاد وقتتون بخیر")
        assertTrue(js.contains("isElementVisible(inputs[k])"))
    }

    @Test
    fun shouldAutoOpenChatPanel_blockedWhileSessionDetailsDismissInFlight() {
        assertTrue(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                chatPanelOpeningInFlight = false,
                modalBlocking = false,
                audioReady = true,
                farewellMode = ChatMessageMode.AUTO,
                isWakeTestSession = false,
                sessionDetailsDismissInFlight = false
            )
        )
        assertFalse(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                chatPanelOpeningInFlight = false,
                modalBlocking = false,
                audioReady = true,
                farewellMode = ChatMessageMode.AUTO,
                isWakeTestSession = false,
                sessionDetailsDismissInFlight = true
            )
        )
    }

    @Test
    fun greetingAutoSend_whenStartTimeSyncedWithServerNow() {
        val serverNow = 1_700_000_000_000L
        val clock = ServerClock().apply { restoreOffset(0L) }
        val session = ClassSession(
            id = "ui_lms_testroom",
            courseTitle = "جلسه تست LMS",
            courseCode = "TEST",
            professor = "سیستم تست",
            startTimeMillis = serverNow,
            endTimeMillis = serverNow + 2 * 60 * 60 * 1000L
        )
        val settings = GreetingSettings(
            mode = ChatMessageMode.AUTO,
            text = "سلام استاد وقتتون بخیر",
            autoWindowMinutes = 10,
            lateMode = LateGreetingMode.CONFIRM
        )
        val action = ChatTimePolicy.evaluateGreeting(
            session = session,
            settings = settings,
            serverClock = clock,
            alreadySent = false,
            nowMillis = serverNow + 2 * 60 * 1000L
        )
        assertTrue(action is TimeAwareChatAction.AutoSend)
        assertEquals("سلام استاد وقتتون بخیر", (action as TimeAwareChatAction.AutoSend).text)
    }

    @Test
    fun greetingSuppressed_whenFarBeforeStart() {
        val serverNow = 1_700_000_000_000L
        val clock = ServerClock().apply { restoreOffset(0L) }
        val session = ClassSession(
            id = "ui_lms_testroom",
            courseTitle = "جلسه تست LMS",
            courseCode = "TEST",
            professor = "سیستم تست",
            startTimeMillis = serverNow + 60 * 60 * 1000L,
            endTimeMillis = serverNow + 3 * 60 * 60 * 1000L
        )
        val settings = GreetingSettings(
            mode = ChatMessageMode.AUTO,
            text = "سلام استاد وقتتون بخیر",
            autoWindowMinutes = 10,
            lateMode = LateGreetingMode.CONFIRM
        )
        val action = ChatTimePolicy.evaluateGreeting(
            session = session,
            settings = settings,
            serverClock = clock,
            alreadySent = false,
            nowMillis = serverNow
        )
        assertTrue(action is TimeAwareChatAction.Suppressed)
    }
}
