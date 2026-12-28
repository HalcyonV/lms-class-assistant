package com.example

import android.content.Context
import android.provider.Settings
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.LayoutDirection
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.LocalRepository
import com.example.domain.AppSettings
import com.example.domain.ClassSession
import com.example.domain.LmsCalendarParser
import com.example.domain.LmsScheduleMerger
import com.example.domain.NodeRoomSession
import com.example.domain.NodeRoomSessionState
import com.example.domain.OngoingSessionPolicy
import com.example.domain.PersianTextUtils
import com.example.domain.SchedulerSnapshot
import com.example.domain.ServerClock
import com.example.domain.SessionStatus
import com.example.domain.UserAttendanceStatus
import com.example.ui.ClassSessionCard
import com.example.ui.LIVE_PULSE_PERIOD_MS
import com.example.ui.LiveGreenLamp
import com.example.ui.ScheduleScreen
import com.example.ui.SyncBannerState
import com.example.ui.isSystemAnimationEnabled
import com.example.ui.liveJoinButtonLabel
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.test.runTest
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
class LiveCardUiStage2Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val hex1 = "11112222333344445555666677778888"
    private val hex2 = "aaaabbbbccccddddeeeeffff00001111"

    private fun joinFast(hex: String, num: Int = 1): String =
        "https://lms3.ui.ac.ir/jaam/joinfast/$hex/$num"

    @Test
    fun `button labels match userStatus across all attendance states`() {
        assertEquals("ورود به کلاس", liveJoinButtonLabel(UserAttendanceStatus.IDLE))
        assertEquals("ورود به کلاس", liveJoinButtonLabel(UserAttendanceStatus.ERROR))
        assertEquals("ورود مجدد", liveJoinButtonLabel(UserAttendanceStatus.LEFT_BY_USER))
        assertEquals("بازگشت به کلاس", liveJoinButtonLabel(UserAttendanceStatus.ACTIVE_LISTENING))
        assertEquals("بازگشت به کلاس", liveJoinButtonLabel(UserAttendanceStatus.JOINING))

        val now = 1_760_000_000_000L
        val base = ClassSession(
            id = "btn_idle",
            title = "ساختمان داده",
            startTimeMillis = now - 20 * 60_000L,
            endTimeMillis = now + 40 * 60_000L,
            joinUrl = joinFast(hex1, 1),
            serverStatus = NodeRoomSessionState.LIVE_NOW,
            userStatus = UserAttendanceStatus.IDLE
        )
        val exited = base.copy(id = "btn_left", userStatus = UserAttendanceStatus.LEFT_BY_USER)
        val inside = base.copy(id = "btn_inside", userStatus = UserAttendanceStatus.ACTIVE_LISTENING)

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ScheduleScreen(
                        sessions = listOf(base, exited, inside),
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
                        serverClock = ServerClock(deviceClock = { now }),
                        animationsEnabled = false,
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
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("schedule_screen_list")
            .performScrollToNode(hasTestTag("class_session_card_btn_idle"))
        composeTestRule.onNodeWithTag("join_session_button_btn_idle")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("ورود به کلاس")
        composeTestRule.onNodeWithTag("schedule_screen_list")
            .performScrollToNode(hasTestTag("class_session_card_btn_left"))
        composeTestRule.onNodeWithTag("join_session_button_btn_left")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("ورود مجدد")
        composeTestRule.onNodeWithTag("schedule_screen_list")
            .performScrollToNode(hasTestTag("class_session_card_btn_inside"))
        composeTestRule.onNodeWithTag("join_session_button_btn_inside")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("بازگشت به کلاس")
    }

    @Test
    fun `badges show live supplementary and greetingSent accurately`() {
        val now = 1_760_000_000_000L
        val suppGreeted = ClassSession(
            id = "badge_full",
            title = "الگوریتم",
            startTimeMillis = now - 30 * 60_000L,
            endTimeMillis = now + 30 * 60_000L,
            joinUrl = joinFast(hex1, 2),
            serverStatus = NodeRoomSessionState.LIVE_NOW,
            isSupplementary = true,
            greetingSent = true
        )
        val regularSilent = ClassSession(
            id = "badge_min",
            title = "پایگاه داده",
            startTimeMillis = now - 10 * 60_000L,
            endTimeMillis = now + 50 * 60_000L,
            joinUrl = joinFast(hex2, 3),
            serverStatus = NodeRoomSessionState.LIVE_NOW,
            isSupplementary = false,
            greetingSent = false
        )

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ScheduleScreen(
                        sessions = listOf(suppGreeted, regularSilent),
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
                        serverClock = ServerClock(deviceClock = { now }),
                        animationsEnabled = false,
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
        }
        composeTestRule.waitForIdle()

        // Both live cards rendered
        composeTestRule.onNodeWithTag("schedule_screen_list")
            .performScrollToNode(hasTestTag("class_session_card_badge_full"))
        composeTestRule.onNodeWithTag("class_session_card_badge_full").assertIsDisplayed()
        composeTestRule.onNodeWithTag("supplementary_badge_badge_full")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("تکمیلی")
        composeTestRule.onNodeWithTag("greeting_sent_badge_badge_full")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("سلام ارسال شد")

        // Regular non-greeted session must NOT show supplementary or greetingSent badges
        composeTestRule.onNodeWithTag("schedule_screen_list")
            .performScrollToNode(hasTestTag("class_session_card_badge_min"))
        composeTestRule.onNodeWithTag("class_session_card_badge_min").assertIsDisplayed()
        composeTestRule.onNodeWithTag("supplementary_badge_badge_min").assertDoesNotExist()
        composeTestRule.onNodeWithTag("greeting_sent_badge_badge_min").assertDoesNotExist()
    }

    @Test
    fun `progress and remaining time use ServerClock and clamp strictly to 0 to 100`() {
        val start = 1_760_000_000_000L
        val end = start + 100 * 60_000L // 100 minutes duration for exact percent math
        val session = ClassSession(
            id = "prog_1",
            title = "مدار منطقی",
            startTimeMillis = start,
            endTimeMillis = end,
            joinUrl = joinFast(hex1, 9),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )

        // Device clock is at start + 10m, but server clock is 30m ahead -> true elapsed is 40m (40%, 60m left)
        val deviceClockNow = start + 10 * 60_000L
        val serverAheadClock = ServerClock(deviceClock = { deviceClockNow })
        serverAheadClock.restoreOffset(30 * 60_000L, markSynced = true)

        val progress = OngoingSessionPolicy.computeLiveProgressWithServerClock(session, serverAheadClock)
        assertNotNull(progress)
        assertEquals(40, progress!!.percent)
        assertEquals(0.4f, progress.elapsedFraction, 0.001f)
        assertEquals(60 * 60_000L, progress.remainingMillis)
        assertEquals("${PersianTextUtils.formatDurationRemaining(60 * 60_000L)} مانده", progress.remainingLabelFa)

        // Before start -> clamped to 0%
        val before = OngoingSessionPolicy.computeLiveProgress(session, start - 15 * 60_000L)!!
        assertEquals(0, before.percent)
        assertEquals(0f, before.elapsedFraction, 0.0001f)

        // After end -> clamped to 100% and remaining = 0
        val after = OngoingSessionPolicy.computeLiveProgress(session, end + 5 * 60_000L)!!
        assertEquals(100, after.percent)
        assertEquals(1f, after.elapsedFraction, 0.0001f)
        assertEquals(0L, after.remainingMillis)
        assertEquals("زمان کلاس به پایان رسیده", after.remainingLabelFa)

        // Server clock reflected in UI
        composeTestRule.setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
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
                        maskedUsername = "401***123",
                        syncState = SyncBannerState.Idle,
                        serverClock = serverAheadClock,
                        animationsEnabled = false,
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
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("live_remaining_time_prog_1")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("۱ ساعت مانده")
        composeTestRule.onNodeWithTag("live_progress_percent_prog_1")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("۴۰٪")
        composeTestRule.onNodeWithTag("live_progress_bar_prog_1")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(
                SemanticsMatcher.expectValue(
                    SemanticsProperties.ProgressBarRangeInfo,
                    ProgressBarRangeInfo(current = 0.4f, range = 0f..1f)
                )
            )
    }

    @Test
    fun `invalid start or end times return null and hide progress bar and remaining time without crashing`() {
        val now = 1_760_000_000_000L
        val missingEnd = ClassSession(
            id = "bad_end_zero",
            title = "کلاس بدون پایان",
            startTimeMillis = now - 10 * 60_000L,
            endTimeMillis = 0L,
            joinUrl = joinFast(hex1, 4),
            serverStatus = NodeRoomSessionState.LIVE_NOW
        )
        val missingStart = missingEnd.copy(id = "bad_start_zero", startTimeMillis = 0L, endTimeMillis = now + 10 * 60_000L)
        val reversed = missingEnd.copy(id = "bad_reversed", startTimeMillis = now + 10 * 60_000L, endTimeMillis = now - 10 * 60_000L)
        val equal = missingEnd.copy(id = "bad_equal", startTimeMillis = now, endTimeMillis = now)
        val negative = missingEnd.copy(id = "bad_neg", startTimeMillis = -100L, endTimeMillis = 100L)

        assertNull(OngoingSessionPolicy.computeLiveProgress(missingEnd, now))
        assertNull(OngoingSessionPolicy.computeLiveProgress(missingStart, now))
        assertNull(OngoingSessionPolicy.computeLiveProgress(reversed, now))
        assertNull(OngoingSessionPolicy.computeLiveProgress(equal, now))
        assertNull(OngoingSessionPolicy.computeLiveProgress(negative, now))

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    ClassSessionCard(
                        session = reversed,
                        nowMillis = now,
                        onJoinClick = {},
                        animationsEnabled = false
                    )
                }
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("class_session_card_bad_reversed").assertIsDisplayed()
        composeTestRule.onNodeWithTag("live_progress_bar_bad_reversed").assertDoesNotExist()
        composeTestRule.onNodeWithTag("live_remaining_time_bad_reversed").assertDoesNotExist()
        composeTestRule.onNodeWithTag("live_progress_percent_bad_reversed").assertDoesNotExist()
    }

    @Test
    fun `green lamp respects system animator duration scale 0 reduced motion`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val resolver = context.contentResolver
        val original = Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        try {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
            assertFalse(isSystemAnimationEnabled(context))

            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
            assertTrue(isSystemAnimationEnabled(context))
            assertEquals(1500, LIVE_PULSE_PERIOD_MS)
        } finally {
            Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, original)
        }

        // Verify static state description when reduced motion is active vs pulsing when enabled
        composeTestRule.setContent {
            UiLmsAssistantTheme {
                LiveGreenLamp(animationsEnabled = false)
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "ثابت")
        ).assertIsDisplayed()
    }

    @Test
    fun `green lamp reports pulsing state when animations are enabled`() {
        composeTestRule.mainClock.autoAdvance = false
        composeTestRule.setContent {
            UiLmsAssistantTheme {
                LiveGreenLamp(animationsEnabled = true)
            }
        }
        composeTestRule.mainClock.advanceTimeBy(750L)
        composeTestRule.onNode(
            SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "پالس‌زن")
        ).assertIsDisplayed()
    }

    @Test
    fun `LmsScheduleMerger propagates isSupplementary and MIGRATION_4_5 preserves existing rows`() = runTest {
        val start = 1_760_000_000_000L
        val end = start + 90 * 60_000L
        val suppNode = NodeRoomSession(
            id = "nr_supp",
            courseName = "جبر خطی",
            groupCode = "01",
            sessionNumber = 5,
            title = "جبر خطی تکمیلی",
            jalaliDate = com.example.domain.SimpleDateYmd(1405, 10, 6),
            sourceDateLabel = "06 دی 05",
            startTimeMillis = start,
            endTimeMillis = end,
            startTimeText = "14:00",
            endTimeText = "15:30",
            state = NodeRoomSessionState.LIVE_NOW,
            rawStateText = "زمان برگزاری",
            isSupplementary = true,
            joinUrl = joinFast(hex1, 11),
            normalizedHex = hex1
        )
        val todayOverlay = ClassSession(
            id = LmsCalendarParser.stableSessionIdFromHex(hex1),
            title = "جبر خطی",
            startTimeMillis = start,
            endTimeMillis = end,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hex1",
            sourceDateLabel = "06 دی 05",
            serverStatus = NodeRoomSessionState.LIVE_NOW,
            isSupplementary = false
        )
        val merged = LmsScheduleMerger.mergeSessions(listOf(todayOverlay), listOf(suppNode))
        assertEquals(1, merged.sessions.size)
        assertTrue(merged.sessions[0].isSupplementary)
        assertEquals(joinFast(hex1, 11), merged.sessions[0].joinUrl)

        // Verify MIGRATION_4_5 adds isSupplementary defaulting to 0 without losing rows
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_v4_v5.db"
        context.deleteDatabase(dbName)
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(4) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE IF NOT EXISTS class_sessions (
                            id TEXT NOT NULL PRIMARY KEY,
                            title TEXT NOT NULL,
                            startTimeMillis INTEGER NOT NULL,
                            endTimeMillis INTEGER NOT NULL,
                            joinUrl TEXT NOT NULL,
                            sourceDateLabel TEXT NOT NULL,
                            status TEXT NOT NULL,
                            greetingSent INTEGER NOT NULL,
                            closingSent INTEGER NOT NULL,
                            isDryRun INTEGER NOT NULL,
                            autoJoinEnabled INTEGER NOT NULL DEFAULT 1,
                            serverStatus TEXT NOT NULL DEFAULT 'UNKNOWN',
                            userStatus TEXT NOT NULL DEFAULT 'IDLE',
                            endedByInstructor INTEGER NOT NULL DEFAULT 0
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        """
                        INSERT INTO class_sessions
                        (id, title, startTimeMillis, endTimeMillis, joinUrl, sourceDateLabel, status, greetingSent, closingSent, isDryRun, autoJoinEnabled, serverStatus, userStatus, endedByInstructor)
                        VALUES ('s1', 'درس قدیمی', $start, $end, '${joinFast(hex2, 1)}', '06 دی 05', 'SCHEDULED', 1, 0, 0, 1, 'LIVE_NOW', 'LEFT_BY_USER', 0)
                        """.trimIndent()
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val rawDb = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_4_5.migrate(rawDb)
            val cursor = rawDb.query("SELECT id, userStatus, serverStatus, isSupplementary FROM class_sessions WHERE id = 's1'")
            assertTrue(cursor.moveToFirst())
            assertEquals("s1", cursor.getString(0))
            assertEquals("LEFT_BY_USER", cursor.getString(1))
            assertEquals("LIVE_NOW", cursor.getString(2))
            assertEquals(0, cursor.getInt(3))
            cursor.close()
        } finally {
            rawDb.close()
            context.deleteDatabase(dbName)
        }

        // Verify Room preserves isSupplementary across fresh sync
        val roomDb = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(roomDb)
            repo.saveSyncedSessions(merged.sessions)
            val saved = repo.getSessionById(merged.sessions[0].id)
            assertNotNull(saved)
            assertTrue(saved!!.isSupplementary)
        } finally {
            roomDb.close()
        }
    }
}
