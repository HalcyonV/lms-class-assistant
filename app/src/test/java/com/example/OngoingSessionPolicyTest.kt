package com.example

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.example.domain.ClassSession
import com.example.domain.LateGreetingDecision
import com.example.domain.LateJoinGreetingController
import com.example.domain.MessageDecision
import com.example.domain.MessageTriggerEngine
import com.example.domain.OngoingSessionPolicy
import com.example.domain.SessionStatus
import com.example.scheduler.ClassScheduler
import com.example.service.ClassAssistantService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OngoingSessionPolicyTest {

    private val baseTime = 1_700_000_000_000L
    private val hour = 60 * 60_000L
    private val minute = 60_000L

    private fun makeClass(
        id: String,
        start: Long,
        end: Long,
        status: SessionStatus = SessionStatus.SCHEDULED,
        autoJoinEnabled: Boolean = true,
        isDryRun: Boolean = false
    ) = ClassSession(
        id = id,
        title = "کلاس $id",
        startTimeMillis = start,
        endTimeMillis = end,
        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF",
        status = status,
        autoJoinEnabled = autoJoinEnabled,
        isDryRun = isDryRun
    )

    @Test
    fun `ongoing 8-to-10 class synced at 9 is visible ongoing and selected for immediate auto-join`() {
        val eightAm = baseTime
        val nineAm = baseTime + hour
        val tenAm = baseTime + 2 * hour

        val ongoingClass = makeClass("cls_8_10", start = eightAm, end = tenAm, autoJoinEnabled = true)
        val futureClass = makeClass("cls_11_13", start = baseTime + 3 * hour, end = baseTime + 5 * hour)

        assertFalse(OngoingSessionPolicy.isEnded(ongoingClass, nineAm))
        assertTrue(OngoingSessionPolicy.isOngoing(ongoingClass, nineAm))
        assertTrue(OngoingSessionPolicy.isLateJoin(ongoingClass.startTimeMillis, nineAm))

        val visible = OngoingSessionPolicy.filterVisibleSessions(listOf(futureClass, ongoingClass), nineAm)
        assertEquals(listOf("cls_8_10", "cls_11_13"), visible.map { it.id })

        val candidate = OngoingSessionPolicy.findOngoingAutoJoinCandidate(
            sessions = visible,
            globalAutoJoinEnabled = true,
            nowMillis = nineAm
        )
        assertNotNull(candidate)
        assertEquals("cls_8_10", candidate?.id)
    }

    @Test
    fun `unknown end time uses existing 3-hour window`() {
        val start = baseTime
        val unknownEnd = makeClass("cls_unknown", start = start, end = 0L)

        assertEquals(start + 3 * hour, OngoingSessionPolicy.effectiveEndTimeMillis(unknownEnd))
        assertTrue(OngoingSessionPolicy.isOngoing(unknownEnd, start + hour))
        assertTrue(OngoingSessionPolicy.isOngoing(unknownEnd, start + 3 * hour - minute))
        assertFalse(OngoingSessionPolicy.isEnded(unknownEnd, start + 3 * hour - minute))

        // At and past 3 hours: truly ended and hidden
        assertFalse(OngoingSessionPolicy.isOngoing(unknownEnd, start + 3 * hour))
        assertTrue(OngoingSessionPolicy.isEnded(unknownEnd, start + 3 * hour))
        assertTrue(OngoingSessionPolicy.filterVisibleSessions(listOf(unknownEnd), start + 3 * hour).isEmpty())
        assertNull(
            OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                sessions = listOf(unknownEnd),
                globalAutoJoinEnabled = true,
                nowMillis = start + 3 * hour
            )
        )
    }

    @Test
    fun `instructor-ended and expired classes are hidden while user-exited ongoing class stays visible without auto-join`() {
        val now = baseTime + 3 * hour
        val endedExplicit = makeClass("ended", start = baseTime, end = baseTime + 2 * hour)
        val endedAtBoundary = makeClass("ended_exact", start = baseTime, end = now)
        val endedByInstructor = makeClass(
            "instructor_ended",
            start = now - 30 * minute,
            end = now + hour,
            status = SessionStatus.COMPLETED
        ).copy(endedByInstructor = true)
        val userExitedStickyCompleted = makeClass(
            "user_left_sticky",
            start = now - 30 * minute,
            end = now + hour,
            status = SessionStatus.COMPLETED
        ).copy(userStatus = com.example.domain.UserAttendanceStatus.LEFT_BY_USER)
        val activeFuture = makeClass("future", start = now + hour, end = now + 3 * hour)

        val visible = OngoingSessionPolicy.filterVisibleSessions(
            listOf(endedExplicit, endedAtBoundary, endedByInstructor, userExitedStickyCompleted, activeFuture),
            now
        )
        assertEquals(listOf("user_left_sticky", "future"), visible.map { it.id })

        val candidate = OngoingSessionPolicy.findOngoingAutoJoinCandidate(
            sessions = listOf(endedExplicit, endedAtBoundary, endedByInstructor, userExitedStickyCompleted, activeFuture),
            globalAutoJoinEnabled = true,
            nowMillis = now
        )
        assertNull(candidate)
    }

    @Test
    fun `disabled auto-join keeps ongoing class visible for manual entry without auto-joining`() {
        val now = baseTime + hour
        val ongoingOff = makeClass("cls_off", start = baseTime, end = baseTime + 2 * hour, autoJoinEnabled = false)
        val ongoingOn = makeClass("cls_on", start = baseTime, end = baseTime + 2 * hour, autoJoinEnabled = true)

        assertEquals(
            listOf("cls_off"),
            OngoingSessionPolicy.filterVisibleSessions(listOf(ongoingOff), now).map { it.id }
        )
        assertNull(
            OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                sessions = listOf(ongoingOff),
                globalAutoJoinEnabled = true,
                nowMillis = now
            )
        )
        assertNull(
            OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                sessions = listOf(ongoingOn),
                globalAutoJoinEnabled = false,
                nowMillis = now
            )
        )
    }

    @Test
    fun `auto-join candidate skips already running joining or already auto-joined sessions`() {
        val now = baseTime + hour
        val listening = makeClass("cls_listening", start = baseTime, end = baseTime + 2 * hour, status = SessionStatus.ACTIVE_LISTENING)
        val joining = makeClass("cls_joining", start = baseTime, end = baseTime + 2 * hour, status = SessionStatus.JOINING)
        val alreadyJoined = makeClass("cls_done_once", start = baseTime, end = baseTime + 2 * hour)
        val freshOngoing = makeClass("cls_fresh", start = baseTime, end = baseTime + 2 * hour)

        assertNull(
            OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                sessions = listOf(listening, joining, alreadyJoined),
                globalAutoJoinEnabled = true,
                nowMillis = now,
                alreadyAutoJoinedIds = setOf("cls_done_once")
            )
        )
        val candidate = OngoingSessionPolicy.findOngoingAutoJoinCandidate(
            sessions = listOf(listening, joining, alreadyJoined, freshOngoing),
            globalAutoJoinEnabled = true,
            nowMillis = now,
            alreadyAutoJoinedIds = setOf("cls_done_once")
        )
        assertEquals("cls_fresh", candidate?.id)
    }

    @Test
    fun `isLateJoin is false for future and on-time classes and true past threshold`() {
        val start = baseTime + 30 * minute
        assertFalse(OngoingSessionPolicy.isLateJoin(start, baseTime)) // future
        assertFalse(OngoingSessionPolicy.isLateJoin(start, start)) // exact start
        assertFalse(OngoingSessionPolicy.isLateJoin(start, start + 9 * minute)) // within 10-min grace
        assertTrue(OngoingSessionPolicy.isLateJoin(start, start + 10 * minute)) // at boundary
        assertTrue(OngoingSessionPolicy.isLateJoin(start, start + hour)) // 8:00 joined at 9:00
        assertFalse(OngoingSessionPolicy.isLateJoin(0L, baseTime)) // unknown start
    }

    @Test
    fun `late join greeting requires confirmation sends exact greeting once and skips on decline`() {
        val controller = LateJoinGreetingController()
        controller.reset(isLateJoin = true)
        val engine = MessageTriggerEngine("cls_late", baseTime + 2 * hour)

        // Connected late -> must prompt, never auto-send
        assertEquals(
            LateGreetingDecision.PROMPT_USER,
            controller.evaluateOnConnected(
                isLateJoin = true,
                greetingEnabled = true,
                alreadySent = false,
                sessionClosed = false
            )
        )
        assertTrue(controller.isPromptVisible())
        assertFalse(engine.isGreetingSent())

        // User approves -> fires exact greeting once; double-tap blocked
        assertTrue(controller.onApprove(sessionClosed = false))
        assertFalse(controller.onApprove(sessionClosed = false))
        assertFalse(controller.isPromptVisible())

        val decision = engine.onSessionConnected(greetingEnabled = true)
        assertTrue(decision is MessageDecision.Send)
        assertEquals(MessageTriggerEngine.GREETING_MESSAGE, (decision as MessageDecision.Send).text)
        assertTrue(engine.isGreetingSent())

        // Subsequent evaluation does not re-prompt or duplicate
        assertTrue(engine.onSessionConnected(greetingEnabled = true) is MessageDecision.DuplicateBlocked)

        // Decline path sends nothing and never re-prompts
        val declineController = LateJoinGreetingController()
        declineController.reset(isLateJoin = true)
        val declineEngine = MessageTriggerEngine("cls_decline", baseTime + 2 * hour)
        assertEquals(
            LateGreetingDecision.PROMPT_USER,
            declineController.evaluateOnConnected(isLateJoin = true, greetingEnabled = true, alreadySent = false, sessionClosed = false)
        )
        declineController.onDecline()
        assertFalse(declineController.isPromptVisible())
        assertFalse(declineController.onApprove(sessionClosed = false))
        assertEquals(
            LateGreetingDecision.SKIP,
            declineController.evaluateOnConnected(isLateJoin = true, greetingEnabled = true, alreadySent = false, sessionClosed = false)
        )
        assertFalse(declineEngine.isGreetingSent())
    }

    @Test
    fun `normal on-time class sends greeting automatically without confirmation prompt`() {
        val controller = LateJoinGreetingController()
        controller.reset(isLateJoin = false)
        assertEquals(
            LateGreetingDecision.AUTO_SEND,
            controller.evaluateOnConnected(
                isLateJoin = false,
                greetingEnabled = true,
                alreadySent = false,
                sessionClosed = false
            )
        )
        assertFalse(controller.isPromptVisible())
    }

    @Test
    fun `closing session dismisses pending late greeting prompt and blocks approval`() {
        val controller = LateJoinGreetingController()
        controller.reset(isLateJoin = true)
        assertEquals(
            LateGreetingDecision.PROMPT_USER,
            controller.evaluateOnConnected(isLateJoin = true, greetingEnabled = true, alreadySent = false, sessionClosed = false)
        )
        assertTrue(controller.isPromptVisible())

        controller.onSessionClosed()
        assertFalse(controller.isPromptVisible())
        assertFalse(controller.onApprove(sessionClosed = false))
        assertEquals(
            LateGreetingDecision.WAIT,
            controller.evaluateOnConnected(isLateJoin = true, greetingEnabled = true, alreadySent = false, sessionClosed = true)
        )
    }

    @Test
    fun `buildSessionOpenIntent forwards EXTRA_LATE_JOIN accurately`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val lateIntent: Intent = ClassAssistantService.buildSessionOpenIntent(
            context = context,
            classId = "cls_late",
            classTitle = "ریاضی عمومی",
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF",
            startTimeMillis = baseTime,
            endTimeMillis = baseTime + 2 * hour,
            isManualMode = false,
            isLateJoin = true
        )
        assertTrue(lateIntent.getBooleanExtra(ClassScheduler.EXTRA_LATE_JOIN, false))

        val normalIntent: Intent = ClassAssistantService.buildSessionOpenIntent(
            context = context,
            classId = "cls_normal",
            classTitle = "فیزیک",
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF",
            startTimeMillis = baseTime + hour,
            endTimeMillis = baseTime + 3 * hour,
            isManualMode = false
        )
        assertFalse(normalIntent.getBooleanExtra(ClassScheduler.EXTRA_LATE_JOIN, true))
    }
}
