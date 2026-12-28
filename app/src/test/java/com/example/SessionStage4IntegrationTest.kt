package com.example

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.ChatMessageMode
import com.example.domain.ChatTimePolicy
import com.example.domain.ClassSession
import com.example.domain.FarewellChatCounter
import com.example.domain.FarewellSettings
import com.example.domain.FarewellTriggerDecision
import com.example.domain.MessageTriggerEngine
import com.example.domain.ServerClock
import com.example.domain.TimeAwareChatAction
import com.example.scheduler.ClassScheduler
import com.example.service.ClassAssistantService
import com.example.session.SessionStage4Rules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SessionStage4IntegrationTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath)
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not find project file: $relativePath (cwd=${File(".").absolutePath})")
    }

    @Test
    fun `waiting room survives over 60 seconds enforces ceiling intervals and stop message`() {
        val start = 1_000_000_000L
        val after90Sec = start + 90_000L

        // Wait over 60s must NOT trigger stop when end time is unknown or later
        assertFalse(
            SessionStage4Rules.shouldStopWaiting(
                waitingSinceMillis = start,
                nowMillis = after90Sec,
                endTimeMillis = 0L,
                serverNowMillis = after90Sec
            )
        )
        assertEquals(
            "منتظر فعال شدن کلاس توسط استاد... (1 دقیقه)",
            SessionStage4Rules.buildWaitingStatusLabel(1)
        )

        // Known end time shorter than 90m (40m): stops at class end time
        val end40m = start + 40 * 60_000L
        assertFalse(SessionStage4Rules.shouldStopWaiting(start, start + 39 * 60_000L, end40m, start + 39 * 60_000L))
        assertTrue(SessionStage4Rules.shouldStopWaiting(start, start + 40 * 60_000L, end40m, end40m))

        // Known end time longer than 90m (180m): caps waiting at 90m
        val end180m = start + 180 * 60_000L
        assertFalse(SessionStage4Rules.shouldStopWaiting(start, start + 89 * 60_000L, end180m, start + 89 * 60_000L))
        assertTrue(SessionStage4Rules.shouldStopWaiting(start, start + 90 * 60_000L, end180m, start + 90 * 60_000L))

        // Unknown end time (0L): caps waiting at 60m
        assertFalse(SessionStage4Rules.shouldStopWaiting(start, start + 59 * 60_000L, 0L, start + 59 * 60_000L))
        assertTrue(SessionStage4Rules.shouldStopWaiting(start, start + 60 * 60_000L, 0L, start + 60 * 60_000L))

        // Exact graceful stop message
        assertEquals(
            "استاد پس از 60 دقیقه وارد جلسه نشد؛ انتظار متوقف شد.",
            SessionStage4Rules.buildWaitingStoppedMessage(60)
        )

        // Reload cadence & session renew interval
        assertTrue(SessionStage4Rules.waitingReloadIntervalMillis(isOnBbbUrl = false) in 50_000L..60_000L)
        assertEquals(90_000L, SessionStage4Rules.waitingReloadIntervalMillis(isOnBbbUrl = true))
        assertEquals(12 * 60_000L, SessionStage4Rules.WAITING_SESSION_RENEW_MILLIS)

        // Waiting room in SessionActivity resets loadStartedMillis, clears FLAG_KEEP_SCREEN_ON, and reads latest joinUrl from DB
        val sessionSrc = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        assertTrue(sessionSrc.contains("loadStartedMillis = 0L"))
        assertTrue(sessionSrc.contains("window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)"))
        assertTrue(sessionSrc.contains("app.container.repository.getSessionById(classId)?.joinUrl"))
    }

    @Test
    fun `onNewIntent does not reload inside BBB even when joinfuture changes to joinfast`() {
        val futureUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/ABC123"
        val fastUrl = "https://lms3.ui.ac.ir/jaam/joinfast/ABC123"
        val otherUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/XYZ999"

        // Same class, inside BBB, URL changed joinfuture -> joinfast => MUST NOT reload
        assertFalse(
            SessionStage4Rules.shouldReloadOnNewIntent(
                currentClassId = "cls_1",
                currentJoinUrl = futureUrl,
                newClassId = "cls_1",
                newJoinUrl = fastUrl,
                isCurrentlyInsideBbb = true
            )
        )
        // Same class, exact same URL, outside BBB => MUST NOT reload
        assertFalse(
            SessionStage4Rules.shouldReloadOnNewIntent(
                currentClassId = "cls_1",
                currentJoinUrl = futureUrl,
                newClassId = "cls_1",
                newJoinUrl = futureUrl,
                isCurrentlyInsideBbb = false
            )
        )
        // Different class => MUST reload
        assertTrue(
            SessionStage4Rules.shouldReloadOnNewIntent(
                currentClassId = "cls_1",
                currentJoinUrl = futureUrl,
                newClassId = "cls_2",
                newJoinUrl = otherUrl,
                isCurrentlyInsideBbb = true
            )
        )
        // Blank URL => MUST NOT reload
        assertFalse(
            SessionStage4Rules.shouldReloadOnNewIntent(
                currentClassId = "cls_1",
                currentJoinUrl = futureUrl,
                newClassId = "cls_2",
                newJoinUrl = "",
                isCurrentlyInsideBbb = false
            )
        )
    }

    @Test
    fun `chat panel auto-open happens at most once and respects manual user close`() {
        assertTrue(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = true
            )
        )
        // Once opened automatically, closing manually MUST NOT trigger re-open
        assertFalse(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = true,
                chatInputVisible = false,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = true
            )
        )
        assertFalse(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = true,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = true
            )
        )
        assertFalse(
            SessionStage4Rules.shouldAutoOpenChatPanel(
                alreadyAutoOpenedOnce = false,
                chatInputVisible = false,
                chatSendInFlight = false,
                audioReadyForModalDismiss = true,
                needPanelForGreetingOrFarewell = false
            )
        )
    }

    @Test
    fun `echo guard ignores own recent message within 8 seconds and allows later identical text`() {
        val sentNorm = "خسته نباشید"
        val sentAt = 500_000L

        assertTrue(SessionStage4Rules.isEchoMessage("خسته نباشيد!", sentNorm, sentAt, sentAt + 500L))
        assertTrue(SessionStage4Rules.isEchoMessage("خسته\u200cنباشید", sentNorm, sentAt, sentAt + 8_000L))
        assertFalse(SessionStage4Rules.isEchoMessage("خسته نباشید", sentNorm, sentAt, sentAt + 8_001L))
        assertFalse(SessionStage4Rules.isEchoMessage("سلام استاد", sentNorm, sentAt, sentAt + 1_000L))
    }

    @Test
    fun `SSL error only fails session for main host and always cancels handler`() {
        assertTrue(SessionStage4Rules.shouldFailOnSslError("https://vc154.ui.ac.ir/html5client/", "https://vc154.ui.ac.ir/bigbluebutton/"))
        assertTrue(SessionStage4Rules.shouldFailOnSslError("", "https://vc154.ui.ac.ir/bigbluebutton/"))
        assertFalse(SessionStage4Rules.shouldFailOnSslError("https://cdn.thirdparty.example/font.woff2", "https://vc154.ui.ac.ir/html5client/"))
    }

    @Test
    fun `farewell triggers on 3 distinct senders within 60 seconds with full filters and ChatTimePolicy`() {
        val base = 1_700_000_000_000L
        val session = ClassSession(
            id = "cls_stage4",
            title = "ساختمان داده‌ها",
            startTimeMillis = base,
            endTimeMillis = base + 90 * 60_000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/12345"
        )
        val settings = FarewellSettings(
            mode = ChatMessageMode.AUTO,
            messageText = "خسته نباشید",
            requiredDistinctSenders = 3,
            windowSeconds = 60
        )
        val clock = ServerClock()
        val counter = FarewellChatCounter(initialJoinedAtMillis = base + 10_000L)

        // Filtered out: pre-join, self, instructor, >6 words
        assertTrue(
            counter.onChatMessageReceived("m0", "u0", "سارا", "خسته نباشید", base + 11_000L, isSelf = false, isInstructor = false, isPreJoin = true, settings = settings)
                is FarewellTriggerDecision.Ignored
        )
        assertTrue(
            counter.onChatMessageReceived("m1", "u1", "خودم", "سلام", base + 12_000L, isSelf = true, isInstructor = false, isPreJoin = false, settings = settings)
                is FarewellTriggerDecision.Ignored
        )
        assertTrue(
            counter.onChatMessageReceived("m2", "u2", "استاد", "خسته نباشید", base + 13_000L, isSelf = false, isInstructor = true, isPreJoin = false, settings = settings)
                is FarewellTriggerDecision.Ignored
        )
        assertTrue(
            counter.onChatMessageReceived("m3", "u3", "امیر", "ببخشید استاد یک سوال درباره تمرین جلسه قبل داشتم خسته نباشید", base + 14_000L, isSelf = false, isInstructor = false, isPreJoin = false, settings = settings)
                is FarewellTriggerDecision.Ignored
        )

        // Sender A spams twice -> counts once
        val d1 = counter.onChatMessageReceived("m4", "a", "علی", "خسته نباشيد", base + 20_000L, isSelf = false, isInstructor = false, isPreJoin = false, settings = settings)
        assertTrue(d1 is FarewellTriggerDecision.Counted && d1.distinctSenderCount == 1)
        val d1Spam = counter.onChatMessageReceived("m5", "a", "علی", "خداقوت", base + 25_000L, isSelf = false, isInstructor = false, isPreJoin = false, settings = settings)
        assertTrue(d1Spam is FarewellTriggerDecision.Counted && d1Spam.distinctSenderCount == 1)

        // Sender B -> 2 distinct
        val d2 = counter.onChatMessageReceived("m6", "b", "زهرا", "ممنون استاد", base + 40_000L, isSelf = false, isInstructor = false, isPreJoin = false, settings = settings)
        assertTrue(d2 is FarewellTriggerDecision.Counted && d2.distinctSenderCount == 2)

        // Sender C inside 60s window from A (20s -> 75s = 55s <= 60s) -> reaches 3 -> AUTO send
        val d3 = counter.onChatMessageReceived("m7", "c", "رضا", "خدا قوت", base + 75_000L, isSelf = false, isInstructor = false, isPreJoin = false, settings = settings)
        assertTrue(d3 is FarewellTriggerDecision.Send && d3.distinctSenderCount == 3)

        val action = ChatTimePolicy.evaluateFarewell(session, settings, clock, d3, alreadySent = false)
        assertTrue(action is TimeAwareChatAction.AutoSend && action.text == "خسته نباشید")

        // Rollback allows retry when send wasn't verified
        counter.rollbackUnsent()
        assertFalse(counter.isFarewellSent())
    }

    @Test
    fun `extras are forwarded and deprecated annotations and failSession ERROR contract hold`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val openIntent = ClassAssistantService.buildSessionOpenIntent(
            context = context,
            classId = "c_ext",
            classTitle = "ریاضی",
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/111",
            startTimeMillis = 1000L,
            endTimeMillis = 2000L,
            isManualMode = false,
            isLateJoin = false,
            sourceDateLabel = "دوشنبه - 7 دی ماه 1405",
            userDisplayName = "علی رضایی"
        )
        assertEquals("دوشنبه - 7 دی ماه 1405", openIntent.getStringExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL))
        assertEquals("علی رضایی", openIntent.getStringExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME))

        // MessageTriggerEngine must be marked @Deprecated
        assertNotNull(MessageTriggerEngine::class.java.getAnnotation(Deprecated::class.java))

        // ClassAssistantService.stopSessionGracefully must cancel alarm alert
        val serviceSrc = resolveProjectFile("app/src/main/java/com/example/service/ClassAssistantService.kt").readText()
        val gracefulIdx = serviceSrc.indexOf("private fun stopSessionGracefully()")
        assertTrue(gracefulIdx >= 0)
        val gracefulBlock = serviceSrc.substring(gracefulIdx, (gracefulIdx + 350).coerceAtMost(serviceSrc.length))
        assertTrue(gracefulBlock.contains("cancelAlarmAlert(this)"))

        // MainViewModel forwards both extras
        val vmSrc = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        assertTrue(vmSrc.contains("putExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL, target.sourceDateLabel)"))
        assertTrue(vmSrc.contains("putExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME, container.userDisplayName.value.orEmpty())"))

        // SessionActivity: durable flags ONLY after verified, failSession sets ERROR & clears confirmations,
        // no live onClockTick / lateJoinGreetingController, confirmation timer paused when quick dialog open
        val sessionSrc = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()
        assertFalse(sessionSrc.contains("lateJoinGreetingController"))
        assertFalse(sessionSrc.contains("onClockTick"))
        assertTrue(sessionSrc.contains("isQuickDialogOpen"))
        assertTrue(sessionSrc.contains("onChatMessageV2"))
        assertTrue(sessionSrc.contains("buildInstallChatObserverJs("))

        val dispatchIdx = sessionSrc.indexOf("private fun dispatchConfirmedChatMessage(")
        assertTrue(dispatchIdx >= 0)
        val dispatchBlock = sessionSrc.substring(dispatchIdx, sessionSrc.indexOf("private fun sendQuickComment("))
        assertFalse(dispatchBlock.contains("markGreetingSentDurable"))
        assertFalse(dispatchBlock.contains("markFarewellSentDurable"))

        val failIdx = sessionSrc.indexOf("private fun failSession(")
        assertTrue(failIdx >= 0)
        val failBlock = sessionSrc.substring(failIdx, sessionSrc.indexOf("private fun unifiedNowMillis("))
        assertTrue(failBlock.contains("chatConfirmController.onSessionClosed()"))
        assertTrue(failBlock.contains("pendingChatConfirmState.value = null"))
        assertTrue(failBlock.contains("quickCommentConfirmController.onSessionClosed()"))
        assertTrue(failBlock.contains("pendingQuickConfirmState.value = null"))
        assertTrue(failBlock.contains("UserAttendanceStatus.ERROR"))
        assertTrue(failBlock.contains("SessionStatus.ERROR"))
    }
}
