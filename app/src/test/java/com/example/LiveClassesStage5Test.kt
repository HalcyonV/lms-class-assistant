package com.example

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.example.domain.AppSettings
import com.example.domain.ClassSession
import com.example.domain.NodeRoomSessionState
import com.example.domain.OngoingSessionPolicy
import com.example.domain.PersianTextUtils
import com.example.domain.SchedulerSnapshot
import com.example.domain.ServerClock
import com.example.domain.SessionStatus
import com.example.ui.ScheduleScreen
import com.example.ui.SyncBannerState
import com.example.ui.theme.UiLmsAssistantTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveClassesStage5Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val baseNow = 1_760_000_000_000L
    private val hex1 = "11111111222222223333333344444444"
    private val hex2 = "aaaaaaaabbbbbbbbccccccccdddddddd"
    private val hex3 = "99999999888888887777777766666666"
    private val hexUpcoming = "fedcba9876543210fedcba9876543210"

    private fun joinFastUrl(hex: String, num: Int = 1): String =
        "https://lms3.ui.ac.ir/jaam/joinfast/$hex/$num"

    @Test
    fun `single live class is placed ahead of upcoming classes`() {
        val liveEnd = baseNow + 45 * 60_000L
        val liveSession = ClassSession(
            id = "sess_live_1",
            title = "ساختمان داده",
            startTimeMillis = baseNow - 15 * 60_000L,
            endTimeMillis = liveEnd,
            joinUrl = joinFastUrl(hex1, 10),
            status = SessionStatus.ACTIVE_LISTENING,
            serverStatus = NodeRoomSessionState.LIVE_NOW,
            greetingSent = true,
            closingSent = false
        )
        val upcoming = ClassSession(
            id = "sess_up_1",
            title = "الگوریتم",
            startTimeMillis = baseNow + 3 * 60 * 60_000L,
            endTimeMillis = baseNow + 5 * 60 * 60_000L,
            joinUrl = joinFastUrl(hexUpcoming, 1),
            status = SessionStatus.SCHEDULED,
            serverStatus = NodeRoomSessionState.UPCOMING
        )

        assertTrue(OngoingSessionPolicy.isLiveNow(liveSession, baseNow))
        assertFalse(OngoingSessionPolicy.isLiveNow(upcoming, baseNow))

        val ordered = OngoingSessionPolicy.filterVisibleSessions(
            sessions = listOf(upcoming, liveSession),
            nowMillis = baseNow
        )
        assertEquals(listOf("sess_live_1", "sess_up_1"), ordered.map { it.id })
    }

    @Test
    fun `ui shows dedicated live section with green lamp end time instant join and separate statuses`() {
        val realNow = System.currentTimeMillis()
        val liveEnd = realNow + 50 * 60_000L
        val liveSession = ClassSession(
            id = "ui_live_1",
            title = "مدار منطقی",
            startTimeMillis = realNow - 20 * 60_000L,
            endTimeMillis = liveEnd,
            joinUrl = joinFastUrl(hex1, 7),
            status = SessionStatus.ACTIVE_LISTENING,
            serverStatus = NodeRoomSessionState.LIVE_NOW,
            greetingSent = true,
            closingSent = true
        )
        val expectedEndText = "پایان: ${PersianTextUtils.formatTehranTime(liveEnd)}"
        var joinedId: String? = null

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                ScheduleScreen(
                    sessions = listOf(liveSession),
                    settings = AppSettings(autoJoinEnabled = true),
                    schedulerSnapshot = SchedulerSnapshot(
                        notificationsGranted = true,
                        exactAlarmGranted = true,
                        batteryUnrestricted = true,
                        fullScreenIntentGranted = true
                    ),
                    hasActiveSession = true,
                    maskedUsername = "401***123",
                    syncState = SyncBannerState.Idle,
                    onLoginClick = {},
                    onWebViewLoginClick = {},
                    onRefreshClick = {},
                    onToggleOperationMode = {},
                    onRescheduleClick = {},
                    onRequestNotificationPermission = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                    onJoinSessionClick = { joinedId = it.id },
                    onOpenTestRoomClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("live_sessions_section_header").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_section_green_lamp").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_lamp_ui_live_1").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_end_time_ui_live_1")
            .assertIsDisplayed()
            .assertTextContains(expectedEndText)
        composeTestRule.onNodeWithTag("local_status_ui_live_1")
            .assertIsDisplayed()
            .assertTextContains("محلی: ${SessionStatus.ACTIVE_LISTENING.labelFa}")
        composeTestRule.onNodeWithTag("greeting_sent_badge_ui_live_1")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("سلام ارسال شد")
        composeTestRule.onNodeWithTag("closing_sent_badge_ui_live_1")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("خسته نباشید")
        composeTestRule.onNodeWithTag("join_session_button_ui_live_1")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("ورود به کلاس")
            .performClick()

        assertEquals("ui_live_1", joinedId)
    }

    @Test
    fun `multiple live classes are all listed and sorted by earliest effective end time`() {
        val lateEnd = ClassSession(
            id = "live_late_end",
            title = "ریاضی مهندسی",
            startTimeMillis = baseNow - 30 * 60_000L,
            endTimeMillis = baseNow + 90 * 60_000L,
            joinUrl = joinFastUrl(hex1, 1),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val unknownEnd = ClassSession(
            id = "live_unknown_end",
            title = "سیستم‌های عامل",
            startTimeMillis = baseNow - 10 * 60_000L,
            endTimeMillis = 0L, // effective end = start + 3h = baseNow + 170m
            joinUrl = joinFastUrl(hex2, 2),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val earliestEnd = ClassSession(
            id = "live_earliest_end",
            title = "پایگاه داده",
            startTimeMillis = baseNow - 50 * 60_000L,
            endTimeMillis = baseNow + 15 * 60_000L,
            joinUrl = joinFastUrl(hex3, 3),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val upcoming = ClassSession(
            id = "upcoming_1",
            title = "شبکه",
            startTimeMillis = baseNow + 2 * 60 * 60_000L,
            endTimeMillis = baseNow + 4 * 60 * 60_000L,
            joinUrl = joinFastUrl(hexUpcoming, 4),
            serverStatus = NodeRoomSessionState.UPCOMING
        )

        val allLive = OngoingSessionPolicy.getLiveSessionsSorted(
            sessions = listOf(unknownEnd, upcoming, lateEnd, earliestEnd),
            nowMillis = baseNow
        )
        assertEquals(
            listOf("live_earliest_end", "live_late_end", "live_unknown_end"),
            allLive.map { it.id }
        )

        val visible = OngoingSessionPolicy.filterVisibleSessions(
            sessions = listOf(upcoming, unknownEnd, lateEnd, earliestEnd),
            nowMillis = baseNow
        )
        assertEquals(
            listOf("live_earliest_end", "live_late_end", "live_unknown_end", "upcoming_1"),
            visible.map { it.id }
        )
    }

    @Test
    fun `auto join ON picks earliest valid live class and auto join OFF returns null`() {
        val invalidLinkEarlier = ClassSession(
            id = "live_bad_link",
            title = "کلاس بدون لینک",
            startTimeMillis = baseNow - 30 * 60_000L,
            endTimeMillis = baseNow + 10 * 60_000L,
            joinUrl = "https://lms3.ui.ac.ir/testroom",
            autoJoinEnabled = true,
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val validLive = ClassSession(
            id = "live_valid",
            title = "هوش مصنوعی",
            startTimeMillis = baseNow - 20 * 60_000L,
            endTimeMillis = baseNow + 40 * 60_000L,
            joinUrl = joinFastUrl(hex1, 9),
            autoJoinEnabled = true,
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val validButDisabled = ClassSession(
            id = "live_disabled",
            title = "مدیریت پروژه",
            startTimeMillis = baseNow - 20 * 60_000L,
            endTimeMillis = baseNow + 20 * 60_000L,
            joinUrl = joinFastUrl(hex2, 5),
            autoJoinEnabled = false,
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )

        val candidateOn = OngoingSessionPolicy.findOngoingAutoJoinCandidate(
            sessions = listOf(invalidLinkEarlier, validButDisabled, validLive),
            globalAutoJoinEnabled = true,
            nowMillis = baseNow
        )
        assertNotNull(candidateOn)
        assertEquals("live_valid", candidateOn?.id)

        val candidateOff = OngoingSessionPolicy.findOngoingAutoJoinCandidate(
            sessions = listOf(invalidLinkEarlier, validButDisabled, validLive),
            globalAutoJoinEnabled = false,
            nowMillis = baseNow
        )
        assertNull(candidateOff)

        // Already listening or joining must not be auto-joined again
        val listening = validLive.copy(status = SessionStatus.ACTIVE_LISTENING)
        assertNull(
            OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                sessions = listOf(listening),
                globalAutoJoinEnabled = true,
                nowMillis = baseNow
            )
        )
    }

    @Test
    fun `missing or invalid live link triggers quick refresh with clean message and no join`() {
        val clock = ServerClock(deviceClock = { baseNow })
        val emptyLink = ClassSession(
            id = "live_empty_link",
            title = "فیزیک",
            startTimeMillis = baseNow - 10 * 60_000L,
            endTimeMillis = baseNow + 50 * 60_000L,
            joinUrl = "",
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val testRoomLink = emptyLink.copy(
            id = "live_testroom",
            joinUrl = "https://lms3.ui.ac.ir/mod/bigbluebuttonbn/testroom"
        )

        assertFalse(OngoingSessionPolicy.hasValidLiveJoinLink(emptyLink))
        assertFalse(OngoingSessionPolicy.hasValidLiveJoinLink(testRoomLink))

        val res1 = OngoingSessionPolicy.validateLiveJoinAttempt(emptyLink, clock, baseNow)
        assertTrue(res1 is OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh)
        val refresh1 = res1 as OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh
        assertFalse(refresh1.isEnded)
        assertTrue(refresh1.reasonFa.contains("لینک معتبر"))

        val res2 = OngoingSessionPolicy.validateLiveJoinAttempt(testRoomLink, clock, baseNow)
        assertTrue(res2 is OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh)
    }

    @Test
    fun `ended session or not held server status triggers quick refresh and preserves flags`() {
        val clock = ServerClock(deviceClock = { baseNow })
        val endedByTime = ClassSession(
            id = "ended_time",
            title = "آمار",
            startTimeMillis = baseNow - 2 * 60 * 60_000L,
            endTimeMillis = baseNow - 11 * 60_000L,
            joinUrl = joinFastUrl(hex1, 3),
            serverStatus = NodeRoomSessionState.LIVE_NOW,
            status = SessionStatus.SCHEDULED,
            greetingSent = true,
            closingSent = true
        )
        val notHeld = ClassSession(
            id = "not_held",
            title = "کارگاه",
            startTimeMillis = baseNow - 5 * 60_000L,
            endTimeMillis = baseNow + 55 * 60_000L,
            joinUrl = joinFastUrl(hex2, 4),
            serverStatus = NodeRoomSessionState.NOT_HELD,
            status = SessionStatus.SCHEDULED,
            greetingSent = true,
            closingSent = false
        )

        assertFalse(OngoingSessionPolicy.isLiveNow(endedByTime, baseNow))
        assertFalse(OngoingSessionPolicy.isLiveNow(notHeld, baseNow))

        val resEnded = OngoingSessionPolicy.validateLiveJoinAttempt(endedByTime, clock, baseNow)
        assertTrue(resEnded is OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh)
        assertTrue((resEnded as OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh).isEnded)
        assertTrue(resEnded.reasonFa.contains("پایان یافته"))

        val resNotHeld = OngoingSessionPolicy.validateLiveJoinAttempt(notHeld, clock, baseNow)
        assertTrue(resNotHeld is OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh)
        assertFalse((resNotHeld as OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh).isEnded)
        assertTrue(resNotHeld.reasonFa.contains("برگزار نشده"))

        // Flags stay intact and server/local statuses remain independent
        assertTrue(endedByTime.greetingSent)
        assertTrue(endedByTime.closingSent)
        assertEquals(NodeRoomSessionState.LIVE_NOW, endedByTime.serverStatus)
        assertEquals(SessionStatus.SCHEDULED, endedByTime.status)
    }

    @Test
    fun `late join flag respects server clock offset during validation`() {
        // Device clock is 15 minutes behind server clock -> server says 12 min past start (late join!)
        val start = baseNow - 0L
        val clock = ServerClock(deviceClock = { baseNow })
        clock.restoreOffset(savedOffsetMillis = 12 * 60_000L, markSynced = true)

        val session = ClassSession(
            id = "live_late_server_clock",
            title = "مترجم‌ها",
            startTimeMillis = start,
            endTimeMillis = baseNow + 90 * 60_000L,
            joinUrl = joinFastUrl(hex1, 12),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )

        val result = OngoingSessionPolicy.validateLiveJoinAttempt(
            session = session,
            serverClock = clock
        )
        assertTrue(result is OngoingSessionPolicy.LiveJoinCheckResult.ReadyToJoin)
        assertTrue((result as OngoingSessionPolicy.LiveJoinCheckResult.ReadyToJoin).isLateJoin)
    }

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h1400dp-xxhdpi")
    fun `ui renders all live classes sorted by end time and shows quick refresh reason`() {
        val realNow = System.currentTimeMillis()
        val liveLater = ClassSession(
            id = "ui_live_later",
            title = "کلاس دوم",
            startTimeMillis = realNow - 10 * 60_000L,
            endTimeMillis = realNow + 90 * 60_000L,
            joinUrl = joinFastUrl(hex1, 1),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val liveSooner = ClassSession(
            id = "ui_live_sooner",
            title = "کلاس اول",
            startTimeMillis = realNow - 30 * 60_000L,
            endTimeMillis = realNow + 20 * 60_000L,
            joinUrl = joinFastUrl(hex2, 2),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val refreshReason = "لینک معتبر ورود زنده برای این کلاس در دسترس نیست؛ در حال تازه‌سازی سریع برنامه..."

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                ScheduleScreen(
                    sessions = listOf(liveLater, liveSooner),
                    settings = AppSettings(autoJoinEnabled = false),
                    schedulerSnapshot = SchedulerSnapshot(
                        notificationsGranted = true,
                        exactAlarmGranted = true,
                        batteryUnrestricted = true,
                        fullScreenIntentGranted = true
                    ),
                    hasActiveSession = true,
                    maskedUsername = "401***123",
                    syncState = SyncBannerState.Syncing(refreshReason),
                    onLoginClick = {},
                    onWebViewLoginClick = {},
                    onRefreshClick = {},
                    onToggleOperationMode = {},
                    onRescheduleClick = {},
                    onRequestNotificationPermission = {},
                    onOpenExactAlarmSettings = {},
                    onOpenBatterySettings = {},
                    onJoinSessionClick = {},
                    onOpenTestRoomClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("sync_status_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText(refreshReason).assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_sessions_section_header").assertIsDisplayed()
        val soonerTop = composeTestRule.onNodeWithTag("class_session_card_ui_live_sooner")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot.top
        val laterTop = composeTestRule.onNodeWithTag("class_session_card_ui_live_later")
            .assertIsDisplayed()
            .fetchSemanticsNode().boundsInRoot.top
        assertTrue("Expected earlier-ending live class above later-ending class", soonerTop < laterTop)
    }
}
