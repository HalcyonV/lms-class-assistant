package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.MessageDecision
import com.example.domain.MessageKind
import com.example.domain.MessageTriggerEngine
import com.example.service.ClassAssistantService
import com.example.session.BbbAutomationScripts
import com.example.session.BbbRoomInspection
import com.example.session.ClassEndDetector
import com.example.session.ClassEndState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClassEndDetectorTest {

    private val bbbUrl = "https://vc154.ui.ac.ir/html5client/?sessionToken=abc"

    private fun enteredRoomInspection(
        audioState: String = "connected_listen_only",
        chatInputVisible: Boolean = true,
        hasUsersList: Boolean = true
    ) = BbbRoomInspection(
        inMeeting = true,
        hasSlides = true,
        hasUsersList = hasUsersList,
        audioState = audioState,
        chatInputVisible = chatInputVisible,
        chatToggleAvailable = true,
        usersToggleAvailable = true
    )

    private fun endedPageInspection(hasMeetingEndedText: Boolean = true) = BbbRoomInspection(
        inMeeting = false,
        hasSlides = false,
        hasUsersList = false,
        audioState = "unknown",
        chatInputVisible = false,
        chatToggleAvailable = false,
        usersToggleAvailable = false,
        hasErrorText = hasMeetingEndedText,
        hasMeetingEndedText = hasMeetingEndedText
    )

    @Test
    fun `rejects ended page and LMS return before definite meeting entry`() {
        val detector = ClassEndDetector(stabilityWindowMillis = 6_000L)

        // Slides alone or empty shell should NOT count as definite entry
        val slidesOnly = BbbRoomInspection(inMeeting = true, hasSlides = true, audioState = "unknown")
        assertEquals(
            ClassEndState.NotEntered,
            detector.evaluate(slidesOnly, bbbUrl, isNetworkOffline = false, nowMillis = 1_000L)
        )
        assertFalse(detector.hasEntered())

        // Ended page seen before genuine entry must stay NotEntered (never COMPLETED)
        assertEquals(
            ClassEndState.NotEntered,
            detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 2_000L)
        )
        assertEquals(
            ClassEndState.NotEntered,
            detector.evaluate(endedPageInspection(false), "https://lms3.ui.ac.ir/", isNetworkOffline = false, nowMillis = 10_000L)
        )
        assertFalse(detector.isConfirmed())
    }

    @Test
    fun `confirms definite entry on chat, audio, or users list alone`() {
        val chatDetector = ClassEndDetector()
        assertEquals(
            ClassEndState.Active,
            chatDetector.evaluate(
                BbbRoomInspection(chatToggleAvailable = true),
                bbbUrl,
                isNetworkOffline = false,
                nowMillis = 0L
            )
        )
        assertTrue(chatDetector.hasEntered())

        val audioDetector = ClassEndDetector()
        assertEquals(
            ClassEndState.Active,
            audioDetector.evaluate(
                BbbRoomInspection(audioState = "modal_open"),
                bbbUrl,
                isNetworkOffline = false,
                nowMillis = 0L
            )
        )
        assertTrue(audioDetector.hasEntered())

        val usersDetector = ClassEndDetector()
        assertEquals(
            ClassEndState.Active,
            usersDetector.evaluate(
                BbbRoomInspection(hasUsersList = true),
                bbbUrl,
                isNetworkOffline = false,
                nowMillis = 0L
            )
        )
        assertTrue(usersDetector.hasEntered())
    }

    @Test
    fun `confirms class end after real entry when ended page stays stable`() {
        val detector = ClassEndDetector(stabilityWindowMillis = 6_000L)
        assertEquals(
            ClassEndState.Active,
            detector.evaluate(enteredRoomInspection(), bbbUrl, isNetworkOffline = false, nowMillis = 1_000L)
        )

        val firstPending = detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 2_000L)
        assertTrue(firstPending is ClassEndState.Pending)

        val secondPending = detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 7_500L)
        assertTrue(secondPending is ClassEndState.Pending)
        assertFalse(detector.isConfirmed())

        val confirmed = detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 8_000L)
        assertTrue(confirmed is ClassEndState.Confirmed)
        assertTrue(detector.isConfirmed())
    }

    @Test
    fun `confirms class end on return to lms3 outside join paths and ignores join URLs`() {
        assertTrue(ClassEndDetector.isReturnedToLmsUrl("https://lms3.ui.ac.ir/"))
        assertTrue(ClassEndDetector.isReturnedToLmsUrl("https://lms3.ui.ac.ir/pages/calendar/"))
        assertFalse(ClassEndDetector.isReturnedToLmsUrl("https://lms3.ui.ac.ir/jaam/joinfuture/0123456789abcdef0123456789abcdef"))
        assertFalse(ClassEndDetector.isReturnedToLmsUrl("https://lms3.ui.ac.ir/jaam/joinfast/0123456789abcdef0123456789abcdef/12345"))
        assertFalse(ClassEndDetector.isReturnedToLmsUrl("https://lms3.ui.ac.ir/jaam/joinfast/0123456789ABCDEF0123456789ABCDEF/999"))
        assertFalse(ClassEndDetector.isReturnedToLmsUrl("https://lms3.ui.ac.ir/jaam/testroom"))
        assertFalse(ClassEndDetector.isReturnedToLmsUrl("https://lms3.ui.ac.ir/bigbluebutton/api/join"))
        assertFalse(ClassEndDetector.isReturnedToLmsUrl("https://vc154.ui.ac.ir/html5client/?sessionToken=abc"))
        assertFalse(ClassEndDetector.isReturnedToLmsUrl("http://lms3.ui.ac.ir/"))

        val detector = ClassEndDetector(stabilityWindowMillis = 6_000L)
        detector.evaluate(enteredRoomInspection(), bbbUrl, isNetworkOffline = false, nowMillis = 0L)

        // Still inside joinfuture or joinfast URL -> must NOT trigger pending
        assertEquals(
            ClassEndState.Active,
            detector.evaluate(
                endedPageInspection(false),
                "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789abcdef0123456789abcdef",
                isNetworkOffline = false,
                nowMillis = 1_000L
            )
        )
        assertEquals(
            ClassEndState.Active,
            detector.evaluate(
                endedPageInspection(false),
                "https://lms3.ui.ac.ir/jaam/joinfast/0123456789ABCDEF0123456789ABCDEF/45678",
                isNetworkOffline = false,
                nowMillis = 1_500L
            )
        )

        // Returned to LMS dashboard -> Pending then Confirmed
        val lmsReturn = "https://lms3.ui.ac.ir/my/"
        assertTrue(detector.evaluate(endedPageInspection(false), lmsReturn, isNetworkOffline = false, nowMillis = 2_000L) is ClassEndState.Pending)
        val confirmed = detector.evaluate(endedPageInspection(false), lmsReturn, isNetworkOffline = false, nowMillis = 8_000L)
        assertTrue(confirmed is ClassEndState.Confirmed)
        assertEquals("بازگشت خودکار به صفحه LMS", (confirmed as ClassEndState.Confirmed).reasonFa)
    }

    @Test
    fun `rejects momentary network disconnect and resets stability timer`() {
        val detector = ClassEndDetector(stabilityWindowMillis = 6_000L)
        detector.evaluate(enteredRoomInspection(), bbbUrl, isNetworkOffline = false, nowMillis = 0L)

        assertTrue(detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 1_000L) is ClassEndState.Pending)
        // Brief network drop resets timer back to Active
        assertEquals(
            ClassEndState.Active,
            detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = true, nowMillis = 5_000L)
        )
        // Coming back online restarts the full stability window from 10_000L
        val restarted = detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 10_000L)
        assertTrue(restarted is ClassEndState.Pending)
        assertEquals(0L, (restarted as ClassEndState.Pending).elapsedMillis)
        assertTrue(detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 15_999L) is ClassEndState.Pending)
        assertTrue(detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 16_000L) is ClassEndState.Confirmed)
    }

    @Test
    fun `resets stability timer when any meeting control reappears`() {
        val detector = ClassEndDetector(stabilityWindowMillis = 6_000L)
        detector.evaluate(enteredRoomInspection(), bbbUrl, isNetworkOffline = false, nowMillis = 0L)

        assertTrue(detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 1_000L) is ClassEndState.Pending)

        // Chat control is still visible alongside ended text -> reset timer
        val stillHasChat = endedPageInspection(true).copy(chatToggleAvailable = true)
        assertEquals(
            ClassEndState.Active,
            detector.evaluate(stillHasChat, bbbUrl, isNetworkOffline = false, nowMillis = 5_000L)
        )
        // Audio still connected -> stays Active
        val stillHasAudio = endedPageInspection(true).copy(audioState = "connected_listen_only")
        assertEquals(
            ClassEndState.Active,
            detector.evaluate(stillHasAudio, bbbUrl, isNetworkOffline = false, nowMillis = 8_000L)
        )
        // Users list still visible -> stays Active
        val stillHasUsers = endedPageInspection(true).copy(hasUsersList = true)
        assertEquals(
            ClassEndState.Active,
            detector.evaluate(stillHasUsers, bbbUrl, isNetworkOffline = false, nowMillis = 10_000L)
        )

        // Full window restarts when all controls are finally gone
        assertTrue(detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 12_000L) is ClassEndState.Pending)
        assertTrue(detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 17_999L) is ClassEndState.Pending)
        assertTrue(detector.evaluate(endedPageInspection(true), bbbUrl, isNetworkOffline = false, nowMillis = 18_000L) is ClassEndState.Confirmed)
    }

    @Test
    fun `allows closing message before close via chat trigger and end time but blocks all sends after close`() {
        // 1) Allowed before close via classmate chat trigger
        val chatEngine = MessageTriggerEngine(classId = "c_chat", endTimeMillis = 0L)
        val beforeCloseChat = chatEngine.onChatMessageReceived(
            messageId = "m1",
            senderName = "دانشجو",
            text = "ممنون استاد خسته نباشید",
            isSelf = false,
            greetingEnabled = true
        )
        assertTrue(beforeCloseChat is MessageDecision.Send)
        assertEquals("خسته نباشید استاد", (beforeCloseChat as MessageDecision.Send).text)
        assertEquals(MessageKind.CLOSING_BY_CHAT, beforeCloseChat.kind)

        // 2) Allowed before close via known scheduled end time
        val timeEngine = MessageTriggerEngine(classId = "c_time", endTimeMillis = 50_000L)
        val beforeCloseTime = timeEngine.onClockTick(nowMillis = 50_000L, greetingEnabled = true)
        assertTrue(beforeCloseTime is MessageDecision.Send)
        assertEquals("خسته نباشید استاد", (beforeCloseTime as MessageDecision.Send).text)
        assertEquals(MessageKind.CLOSING_BY_TIME, beforeCloseTime.kind)

        // 3) Blocked completely after markSessionClosed() (including rollbackUnsent)
        val closedEngine = MessageTriggerEngine(classId = "c_closed", endTimeMillis = 50_000L)
        assertTrue(closedEngine.onClockTick(nowMillis = 50_000L, greetingEnabled = true) is MessageDecision.Send)
        closedEngine.markSessionClosed()
        assertTrue(closedEngine.isSessionClosed())

        // Rollback must be ignored after session close so closingSent remains locked
        closedEngine.rollbackUnsent(MessageKind.CLOSING_BY_TIME)
        assertTrue(closedEngine.isClosingSent())

        assertTrue(closedEngine.onSessionConnected(greetingEnabled = true) is MessageDecision.None)
        assertTrue(
            closedEngine.onChatMessageReceived(
                messageId = "m2",
                senderName = "مریم",
                text = "خسته نباشید",
                isSelf = false,
                greetingEnabled = true
            ) is MessageDecision.None
        )
        assertTrue(closedEngine.onClockTick(nowMillis = 60_000L, greetingEnabled = true) is MessageDecision.None)
        assertTrue(closedEngine.onSimulatedEndReached(greetingEnabled = true) is MessageDecision.None)
    }

    @Test
    fun `inspection script and parser support hasMeetingEndedText`() {
        val script = BbbAutomationScripts.INSPECT_BBB_ROOM_JS
        assertTrue(script.contains("hasMeetingEndedText"))
        assertTrue(script.contains("جلسه پایان یافته"))
        assertTrue(script.contains("meeting has ended"))

        val parsed = BbbRoomInspection.fromJson(
            """{"inMeeting":false,"hasErrorText":true,"hasMeetingEndedText":true,"audioState":"unknown"}"""
        )
        assertTrue(parsed.hasMeetingEndedText)
        assertTrue(parsed.hasErrorText)
        assertTrue(ClassEndDetector.areAllMeetingControlsGone(parsed))
    }

    @Test
    fun `service ACTION_STOP_COMPLETED is distinct and stopCompleted resets active state`() {
        assertNotEquals(ClassAssistantService.ACTION_STOP, ClassAssistantService.ACTION_STOP_COMPLETED)
        val context = ApplicationProvider.getApplicationContext<Context>()
        ClassAssistantService.stopCompleted(context, "class_123", "ریاضی عمومی")
        assertFalse(ClassAssistantService.activeState.value.isRunning)
    }
}
