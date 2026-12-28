package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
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
import com.example.domain.NodeRoomSessionState
import com.example.domain.OngoingSessionPolicy
import com.example.domain.SchedulerSnapshot
import com.example.domain.SessionStatus
import com.example.domain.TwoSourceMergeResult
import com.example.domain.UserAttendanceStatus
import com.example.network.LmsSessionClient
import com.example.scheduler.ClassScheduler
import com.example.ui.ScheduleScreen
import com.example.ui.SyncBannerState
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
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UserExitVsServerStatusBugfixTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val hexLower = "abcdef0123456789abcdef0123456789"
    private val hexUpper = hexLower.uppercase()
    private val stableId = LmsCalendarParser.stableSessionIdFromHex(hexLower)

    private fun newDb(context: Context): AppDatabase =
        Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

    @Test
    fun `1 user exit keeps live card at top with rejoin button and does not end server status`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = newDb(context)
        try {
            val repo = LocalRepository(db)
            val now = System.currentTimeMillis()
            val live = ClassSession(
                id = stableId,
                title = "سیستم‌های عامل",
                startTimeMillis = now - 20 * 60_000L,
                endTimeMillis = now + 60 * 60_000L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/10",
                status = SessionStatus.ACTIVE_LISTENING,
                serverStatus = NodeRoomSessionState.LIVE_NOW,
                userStatus = UserAttendanceStatus.ACTIVE_LISTENING
            )
            repo.saveSyncedSessions(listOf(live))

            // User taps stop / exits
            repo.markUserLeftSession(stableId)
            val afterExit = repo.getSessionById(stableId)!!
            assertEquals(UserAttendanceStatus.LEFT_BY_USER, afterExit.userStatus)
            assertEquals(NodeRoomSessionState.LIVE_NOW, afterExit.serverStatus)
            assertFalse(afterExit.endedByInstructor)
            assertEquals(SessionStatus.SCHEDULED, afterExit.status)
            assertTrue(OngoingSessionPolicy.isLiveNow(afterExit, now))
            assertFalse(OngoingSessionPolicy.isEnded(afterExit, now))

            // Does not force immediate auto-rejoin or schedule surprise alarm
            assertNull(
                OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                    sessions = listOf(afterExit),
                    globalAutoJoinEnabled = true,
                    nowMillis = now
                )
            )
            assertNull(ClassScheduler.computeAlarmTriggerMillis(afterExit, now))

            // UI shows live card at top with «ورود مجدد»
            composeTestRule.setContent {
                UiLmsAssistantTheme {
                    ScheduleScreen(
                        sessions = listOf(afterExit),
                        settings = AppSettings(autoJoinEnabled = true),
                        schedulerSnapshot = SchedulerSnapshot(
                            notificationsGranted = true,
                            exactAlarmGranted = true,
                            batteryUnrestricted = true,
                            fullScreenIntentGranted = true
                        ),
                        hasActiveSession = true,
                        maskedUsername = "401***111",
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
                        onOpenTestRoomClick = {}
                    )
                }
            }
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("live_sessions_section_header").assertIsDisplayed()
            composeTestRule.onNodeWithTag("live_lamp_$stableId").assertIsDisplayed()
            composeTestRule.onNodeWithTag("local_status_$stableId")
                .assertIsDisplayed()
                .assertTextContains(UserAttendanceStatus.LEFT_BY_USER.labelFa, substring = true)
            composeTestRule.onNodeWithTag("join_session_button_$stableId")
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextContains("ورود مجدد")
        } finally {
            db.close()
        }
    }

    @Test
    fun `2 sync after exit keeps single deduplicated live card with latest joinfast verbatim`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = newDb(context)
        try {
            val repo = LocalRepository(db)
            val now = System.currentTimeMillis()
            repo.saveSyncedSessions(
                listOf(
                    ClassSession(
                        id = stableId,
                        title = "هوش مصنوعی",
                        startTimeMillis = now - 30 * 60_000L,
                        endTimeMillis = now + 50 * 60_000L,
                        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexUpper",
                        serverStatus = NodeRoomSessionState.LIVE_NOW,
                        userStatus = UserAttendanceStatus.ACTIVE_LISTENING
                    )
                )
            )
            repo.markUserLeftSession(stableId)
            repo.purgeInvalidLiveSessions(serverNowMillis = now)

            val afterPurge = repo.getLiveSessions()
            assertEquals("purgeInvalidLiveSessions must NOT delete user-exited live class", 1, afterPurge.size)

            // Sync again with duplicate joinfuture + upgraded joinfast (different case + number)
            val latestFast = "https://lms3.ui.ac.ir/jaam/joinfast/$hexUpper/777"
            val fresh = listOf(
                ClassSession(
                    id = "other_id",
                    title = "هوش مصنوعی",
                    startTimeMillis = now - 30 * 60_000L,
                    endTimeMillis = now + 50 * 60_000L,
                    joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexLower",
                    serverStatus = NodeRoomSessionState.LIVE_NOW
                ),
                ClassSession(
                    id = "another_id",
                    title = "هوش مصنوعی",
                    startTimeMillis = now - 30 * 60_000L,
                    endTimeMillis = now + 50 * 60_000L,
                    joinUrl = latestFast,
                    serverStatus = NodeRoomSessionState.LIVE_NOW
                )
            )
            repo.saveSyncedSessions(fresh)

            val all = repo.getLiveSessions()
            assertEquals("Must remain strictly 1 deduplicated session", 1, all.size)
            val single = all.single()
            assertEquals(stableId, single.id)
            assertEquals(latestFast, single.joinUrl)
            assertEquals(UserAttendanceStatus.LEFT_BY_USER, single.userStatus)
            assertEquals(NodeRoomSessionState.LIVE_NOW, single.serverStatus)
            assertTrue(OngoingSessionPolicy.isLiveNow(single, now))
        } finally {
            db.close()
        }
    }

    @Test
    fun `3 exit after greeting and closingSent=true returns to live on LIVE_NOW sync preserving flags`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = newDb(context)
        try {
            val repo = LocalRepository(db)
            val now = System.currentTimeMillis()
            // Simulate old v7.5 sticky COMPLETED row + greetingSent=true + closingSent=true + LEFT_BY_USER
            repo.saveSyncedSessions(
                listOf(
                    ClassSession(
                        id = stableId,
                        title = "شبکه‌های کامپیوتری",
                        startTimeMillis = now - 40 * 60_000L,
                        endTimeMillis = now + 35 * 60_000L,
                        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexLower",
                        status = SessionStatus.COMPLETED,
                        greetingSent = true,
                        closingSent = true,
                        serverStatus = NodeRoomSessionState.LIVE_NOW,
                        userStatus = UserAttendanceStatus.LEFT_BY_USER,
                        endedByInstructor = false
                    )
                )
            )

            // Fresh sync reports «زمان برگزاری» (LIVE_NOW)
            repo.saveSyncedSessions(
                listOf(
                    ClassSession(
                        id = stableId,
                        title = "شبکه‌های کامپیوتری",
                        startTimeMillis = now - 40 * 60_000L,
                        endTimeMillis = now + 35 * 60_000L,
                        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/55",
                        serverStatus = NodeRoomSessionState.LIVE_NOW
                    )
                )
            )

            val restored = repo.getSessionById(stableId)!!
            assertTrue("greetingSent must be preserved", restored.greetingSent)
            assertTrue("closingSent must be preserved", restored.closingSent)
            assertEquals("LEFT_BY_USER must be preserved", UserAttendanceStatus.LEFT_BY_USER, restored.userStatus)
            assertEquals("Sticky non-instructor COMPLETED must clear on LIVE_NOW sync", SessionStatus.SCHEDULED, restored.status)
            assertEquals(NodeRoomSessionState.LIVE_NOW, restored.serverStatus)
            assertTrue("Class MUST return to live even with closingSent=true", OngoingSessionPolicy.isLiveNow(restored, now))
            assertFalse(OngoingSessionPolicy.isEnded(restored, now))

            // Verify rejoin button & sent badges in UI
            composeTestRule.setContent {
                UiLmsAssistantTheme {
                    ScheduleScreen(
                        sessions = listOf(restored),
                        settings = AppSettings(autoJoinEnabled = true),
                        schedulerSnapshot = SchedulerSnapshot(
                            notificationsGranted = true,
                            exactAlarmGranted = true,
                            batteryUnrestricted = true,
                            fullScreenIntentGranted = true
                        ),
                        hasActiveSession = true,
                        maskedUsername = "401***111",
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
                        onOpenTestRoomClick = {}
                    )
                }
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("live_sessions_section_header").assertIsDisplayed()
            composeTestRule.onNodeWithTag("greeting_sent_badge_$stableId")
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextContains("سلام ارسال شد")
            composeTestRule.onNodeWithTag("closing_sent_badge_$stableId")
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextContains("خسته نباشید")
            composeTestRule.onNodeWithTag("join_session_button_$stableId")
                .performScrollTo()
                .assertIsDisplayed()
                .assertTextContains("ورود مجدد")
        } finally {
            db.close()
        }
    }

    @Test
    fun `4 server returning non-live status removes class from live section`() = runTest {
        val now = System.currentTimeMillis()
        val notHeld = ClassSession(
            id = stableId,
            title = "کارگاه نرم‌افزار",
            startTimeMillis = now - 15 * 60_000L,
            endTimeMillis = now + 45 * 60_000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/11",
            serverStatus = NodeRoomSessionState.NOT_HELD
        )
        val upcoming = notHeld.copy(
            id = "up_1",
            serverStatus = NodeRoomSessionState.UPCOMING
        )
        assertFalse(OngoingSessionPolicy.isLiveNow(notHeld, now))
        assertFalse(OngoingSessionPolicy.isLiveNow(upcoming, now))
        assertTrue(OngoingSessionPolicy.getLiveSessionsSorted(listOf(notHeld, upcoming), now).isEmpty())
    }

    @Test
    fun `5 explicit instructor end in BBB ends class and purgeInvalidLiveSessions removes it`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = newDb(context)
        try {
            val repo = LocalRepository(db)
            val now = System.currentTimeMillis()
            repo.saveSyncedSessions(
                listOf(
                    ClassSession(
                        id = stableId,
                        title = "طراحی کامپایلر",
                        startTimeMillis = now - 20 * 60_000L,
                        endTimeMillis = now + 60 * 60_000L,
                        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/22",
                        serverStatus = NodeRoomSessionState.LIVE_NOW,
                        userStatus = UserAttendanceStatus.ACTIVE_LISTENING
                    )
                )
            )

            repo.markEndedByInstructor(stableId)
            val ended = repo.getSessionById(stableId)!!
            assertTrue(ended.endedByInstructor)
            assertTrue(OngoingSessionPolicy.isEnded(ended, now))
            assertFalse(OngoingSessionPolicy.isLiveNow(ended, now))

            // Even after a stale LIVE_NOW sync, explicit instructor end stays respected
            repo.saveSyncedSessions(
                listOf(
                    ended.copy(
                        serverStatus = NodeRoomSessionState.LIVE_NOW,
                        endedByInstructor = false
                    )
                )
            )
            assertTrue(repo.getSessionById(stableId)!!.endedByInstructor)

            repo.purgeInvalidLiveSessions(serverNowMillis = now)
            assertNull(repo.getSessionById(stableId))
        } finally {
            db.close()
        }
    }

    @Test
    fun `6 server clock passing end time plus safety margin ends and purges live class`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = newDb(context)
        try {
            val repo = LocalRepository(db)
            val start = 1_760_000_000_000L
            val end = start + 60 * 60_000L
            val session = ClassSession(
                id = stableId,
                title = "ریاضی گسسته",
                startTimeMillis = start,
                endTimeMillis = end,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/33",
                serverStatus = NodeRoomSessionState.LIVE_NOW,
                userStatus = UserAttendanceStatus.LEFT_BY_USER
            )
            repo.saveSyncedSessions(listOf(session))

            // Inside 10-minute safety margin -> STILL live and NOT purged
            val insideMargin = end + OngoingSessionPolicy.END_SAFETY_MARGIN_MILLIS - 1_000L
            assertTrue(OngoingSessionPolicy.isLiveNow(session, insideMargin))
            assertFalse(OngoingSessionPolicy.isEnded(session, insideMargin))
            repo.purgeInvalidLiveSessions(serverNowMillis = insideMargin)
            assertNotNull(repo.getSessionById(stableId))

            // At or past end + safety margin -> ended and purged
            val pastMargin = end + OngoingSessionPolicy.END_SAFETY_MARGIN_MILLIS
            assertFalse(OngoingSessionPolicy.isLiveNow(session, pastMargin))
            assertTrue(OngoingSessionPolicy.isEnded(session, pastMargin))
            repo.purgeInvalidLiveSessions(serverNowMillis = pastMargin)
            assertNull(repo.getSessionById(stableId))
        } finally {
            db.close()
        }
    }

    @Test
    fun `7 network failure keeps live class and previous cache untouched`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = newDb(context)
        try {
            val repo = LocalRepository(db)
            val now = System.currentTimeMillis()
            repo.saveSyncedSessions(
                listOf(
                    ClassSession(
                        id = stableId,
                        title = "مهندسی اینترنت",
                        startTimeMillis = now - 15 * 60_000L,
                        endTimeMillis = now + 45 * 60_000L,
                        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/44",
                        serverStatus = NodeRoomSessionState.LIVE_NOW,
                        userStatus = UserAttendanceStatus.LEFT_BY_USER,
                        greetingSent = true,
                        closingSent = false
                    )
                )
            )

            val client = LmsSessionClient()
            val failed = client.fetchAndParseMergedScheduleWith {
                Result.failure<String>(IOException("network down")) to Result.failure(IOException("timeout"))
            }
            assertTrue(failed is TwoSourceMergeResult.PartialFailure)
            assertFalse(repo.saveMergedResultSafely(failed))

            val stillThere = repo.getSessionById(stableId)
            assertNotNull("Network failure must NEVER remove live class", stillThere)
            assertEquals(NodeRoomSessionState.LIVE_NOW, stillThere!!.serverStatus)
            assertEquals(UserAttendanceStatus.LEFT_BY_USER, stillThere.userStatus)
            assertTrue(stillThere.greetingSent)
            assertTrue(OngoingSessionPolicy.isLiveNow(stillThere, now))
        } finally {
            db.close()
        }
    }

    @Test
    fun `MIGRATION_3_4 adds userStatus IDLE and endedByInstructor 0 without losing existing rows`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_v3_v4.db"
        context.deleteDatabase(dbName)
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(3) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        """
                        CREATE TABLE class_sessions (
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
                            serverStatus TEXT NOT NULL DEFAULT 'UNKNOWN'
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT INTO class_sessions VALUES ('s1', 'درس', 1000, 2000, 'https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/9', '', 'COMPLETED', 1, 1, 0, 1, 'LIVE_NOW')"
                    )
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_3_4.migrate(db)
            db.query("SELECT status, serverStatus, userStatus, endedByInstructor, greetingSent, closingSent FROM class_sessions WHERE id = 's1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals("COMPLETED", cursor.getString(0))
                assertEquals("LIVE_NOW", cursor.getString(1))
                assertEquals("IDLE", cursor.getString(2))
                assertEquals(0, cursor.getInt(3))
                assertEquals(1, cursor.getInt(4))
                assertEquals(1, cursor.getInt(5))
            }
        } finally {
            db.close()
            helper.close()
            context.deleteDatabase(dbName)
        }
    }
}
