package com.example

import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.LocalRepository
import com.example.domain.AppSettings
import com.example.domain.ClassSession
import com.example.domain.JalaliDateConverter
import com.example.domain.LmsCalendarParser
import com.example.domain.NodeRoomSessionState
import com.example.domain.OngoingSessionPolicy
import com.example.domain.PersianTextUtils
import com.example.domain.SchedulerSnapshot
import com.example.domain.SessionStatus
import com.example.domain.TwoSourceMergeResult
import com.example.network.LmsSessionClient
import com.example.ui.ScheduleScreen
import com.example.ui.SyncBannerState
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.Calendar
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FinalStage7MidClassSyncTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun twoDigit(n: Int): String = String.format(Locale.US, "%02d", n)

    @Test
    @Config(sdk = [36], qualifiers = "w411dp-h1400dp-xxhdpi")
    fun `mid class sync with today real date preserves live class stable id flags local status and mutex safety`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        try {
            val repo = LocalRepository(db)
            val nowMillis = System.currentTimeMillis()
            val calNow = Calendar.getInstance(PersianTextUtils.TEHRAN_TIME_ZONE).apply {
                timeInMillis = nowMillis
            }
            val jy = JalaliDateConverter.gregorianToJalali(
                calNow.get(Calendar.YEAR),
                calNow.get(Calendar.MONTH) + 1,
                calNow.get(Calendar.DAY_OF_MONTH)
            )
            val dayName = JalaliDateConverter.dayOfWeekName(calNow.get(Calendar.DAY_OF_WEEK))
            val monthName = JalaliDateConverter.monthName(jy.month)
            val todayHeader = "$dayName - ${jy.day} $monthName ماه ${jy.year}"
            val yy = twoDigit(jy.year % 100)
            val ddFa = PersianTextUtils.toPersianDigits(twoDigit(jy.day))
            val yyFa = PersianTextUtils.toPersianDigits(yy)

            // Build a guaranteed-ongoing window inside today's Tehran date
            val minuteOfDay = calNow.get(Calendar.HOUR_OF_DAY) * 60 + calNow.get(Calendar.MINUTE)
            val startMin = (minuteOfDay - 20).coerceAtLeast(0)
            val endMin = (minuteOfDay + 50).coerceAtMost(23 * 60 + 55)
            val startH = startMin / 60
            val startM = startMin % 60
            val endH = endMin / 60
            val endM = endMin % 60
            val upcomingStartMin = (endMin + 30).coerceAtMost(23 * 60 + 50)
            val upH = upcomingStartMin / 60
            val upM = upcomingStartMin % 60

            val startMillis = JalaliDateConverter.toTehranEpochMillis(jy.year, jy.month, jy.day, startH, startM)
            val endMillis = JalaliDateConverter.toTehranEpochMillis(jy.year, jy.month, jy.day, endH, endM)
            // Keep test deterministic even if run at 23:55 Tehran time
            val effectiveEndMillis = if (endMillis <= nowMillis) nowMillis + 45 * 60_000L else endMillis
            val effectiveStartMillis = if (startMillis >= nowMillis) nowMillis - 15 * 60_000L else startMillis

            val hexUpper = "0123456789ABCDEF0123456789ABCDEF"
            val hexLower = hexUpper.lowercase()
            val expectedStableId = LmsCalendarParser.stableSessionIdFromHex(hexLower)
            val upHex = "FEDCBA9876543210FEDCBA9876543210"

            // Step 1: Pre-existing live class with joinfuture (uppercase), ACTIVE_LISTENING, greeting already sent
            val initialLive = ClassSession(
                id = expectedStableId,
                title = "مهندسی نرم‌افزار 01-جلسه 10",
                startTimeMillis = effectiveStartMillis,
                endTimeMillis = effectiveEndMillis,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexUpper",
                sourceDateLabel = todayHeader,
                status = SessionStatus.ACTIVE_LISTENING,
                greetingSent = true,
                closingSent = false,
                autoJoinEnabled = true,
                serverStatus = NodeRoomSessionState.UNKNOWN
            )
            repo.saveSyncedSessions(listOf(initialLive))

            // Step 2: Real mid-class HTML payloads from Today calendar + noderooms (upgraded joinfast + testroom noise)
            val startStr = "${twoDigit(startH)}:${twoDigit(startM)}"
            val endStr = "${twoDigit(endH)}:${twoDigit(endM)}"
            val startStrFa = PersianTextUtils.toPersianDigits(startStr)
            val endStrFa = PersianTextUtils.toPersianDigits(endStr)
            val upStr = "${twoDigit(upH)}:${twoDigit(upM)}"

            val calendarHtml = """
                <html dir="rtl"><body>
                  <header><a href="/logout">خروج</a></header>
                  <main>
                    <h4>$todayHeader</h4>
                    <div class="dattime">
                      <a href="/jaam/joinfast/$hexLower/42">مهندسی نرم‌افزار 01-جلسه 10 » شروع از ساعت $startStr در کلاس مهندسی نرم‌افزار 01</a>
                    </div>
                    <div class="dattime">
                      <a href="/jaam/joinfuture/$upHex">پایگاه داده 02-جلسه 5 » شروع از ساعت $upStr در کلاس پایگاه داده 02</a>
                    </div>
                    <div class="dattime">
                      <a href="/jaam/testroom">جلسه تست برگزاری » شروع از ساعت $startStr در کلاس تست</a>
                    </div>
                  </main>
                </body></html>
            """.trimIndent()

            val nodeRoomsHtml = """
                <html dir="rtl"><body>
                  <header><a href="/logout">خروج</a></header>
                  <main>
                    <div class="room">
                      <a href="/jaam/joinfast/$hexLower/42">مهندسی نرم‌افزار 01-جلسه 10 $ddFa $monthName $yyFa ساعت $startStrFa - $endStrFa زمان برگزاری</a>
                    </div>
                    <h3>جلسات تکمیلی</h3>
                    <div class="room">
                      <a href="/jaam/joinfuture/$upHex">پایگاه داده 02-جلسه 5 $ddFa $monthName $yyFa ساعت ${PersianTextUtils.toPersianDigits(upStr)} - ۲۳:۵۹ فرانرسیده</a>
                    </div>
                  </main>
                </body></html>
            """.trimIndent()

            // Step 3: Serialize mid-class sync and cookie-clear under shared sessionMutex
            val client = LmsSessionClient()
            val activeOps = AtomicInteger(0)
            val maxConcurrent = AtomicInteger(0)
            var cookieClearedDuringSync = false
            var syncActive = false

            val syncJob = async {
                client.fetchAndParseMergedScheduleWith {
                    val now = activeOps.incrementAndGet()
                    maxConcurrent.updateAndGet { maxOf(it, now) }
                    syncActive = true
                    delay(80)
                    syncActive = false
                    activeOps.decrementAndGet()
                    Result.success(calendarHtml) to Result.success(nodeRoomsHtml)
                }
            }
            val cookieClearJob = async {
                client.withSessionLock {
                    val now = activeOps.incrementAndGet()
                    maxConcurrent.updateAndGet { maxOf(it, now) }
                    if (syncActive) cookieClearedDuringSync = true
                    delay(40)
                    activeOps.decrementAndGet()
                }
            }
            val (mergeResult, _) = awaitAll(syncJob, cookieClearJob)
            assertEquals("Sync and cookie clear MUST NOT overlap", 1, maxConcurrent.get())
            assertFalse("Cookies must NEVER be cleared mid-sync", cookieClearedDuringSync)
            assertTrue("Expected TwoSourceMergeResult.CompleteSuccess, got $mergeResult", mergeResult is TwoSourceMergeResult.CompleteSuccess)
            val saved = repo.saveMergedResultSafely(mergeResult as TwoSourceMergeResult.CompleteSuccess)
            assertTrue(saved)

            // Step 4: Verify live class survived, ID stayed stable, joinfast kept verbatim, flags & local status intact
            val persistedAfterSync = repo.getLiveSessions()
            assertEquals("Expected 2 real classes (testroom dropped)", 2, persistedAfterSync.size)
            val liveAfterSync = repo.getSessionById(expectedStableId)
            assertNotNull("Live class MUST NOT disappear after mid-class sync", liveAfterSync)
            assertEquals("https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/42", liveAfterSync!!.joinUrl)
            assertEquals(SessionStatus.ACTIVE_LISTENING, liveAfterSync.status)
            assertEquals(NodeRoomSessionState.LIVE_NOW, liveAfterSync.serverStatus)
            assertTrue("greetingSent flag must survive sync", liveAfterSync.greetingSent)
            assertFalse("closingSent flag must survive sync", liveAfterSync.closingSent)
            assertTrue("autoJoinEnabled must survive sync", liveAfterSync.autoJoinEnabled)

            // Step 5: Partial sync failure right after must preserve the live class cache completely
            val failedSync = client.fetchAndParseMergedScheduleWith {
                Result.success("<html dir='rtl'><body></body></html>") to Result.failure(IOException("timeout"))
            }
            assertTrue(failedSync is TwoSourceMergeResult.PartialFailure)
            assertFalse(repo.saveMergedResultSafely(failedSync))
            assertEquals(2, repo.getLiveSessions().size)
            assertNotNull(repo.getSessionById(expectedStableId))

            // Verify live class stays at the top of the ordered list
            val ordered = OngoingSessionPolicy.filterVisibleSessions(persistedAfterSync, nowMillis)
            assertEquals(expectedStableId, ordered.first().id)

            // Step 6: Render ScheduleScreen with real persisted sessions and verify live UI elements
            composeTestRule.setContent {
                UiLmsAssistantTheme {
                    ScheduleScreen(
                        sessions = persistedAfterSync,
                        settings = AppSettings(autoJoinEnabled = true),
                        schedulerSnapshot = SchedulerSnapshot(
                            notificationsGranted = true,
                            exactAlarmGranted = true,
                            batteryUnrestricted = true,
                            fullScreenIntentGranted = true
                        ),
                        hasActiveSession = true,
                        maskedUsername = "401***789",
                        syncState = SyncBannerState.Success("همگام‌سازی موفق"),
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
            composeTestRule.onNodeWithTag("live_section_green_lamp").assertIsDisplayed()
            composeTestRule.onNodeWithTag("live_lamp_$expectedStableId").assertIsDisplayed()
            composeTestRule.onNodeWithTag("live_end_time_$expectedStableId").assertIsDisplayed()
            composeTestRule.onNodeWithTag("local_status_$expectedStableId")
                .assertIsDisplayed()
                .assertTextContains(SessionStatus.ACTIVE_LISTENING.labelFa, substring = true)
            composeTestRule.onNodeWithText("سلام ارسال شد").assertIsDisplayed()
            composeTestRule.onNodeWithTag("join_session_button_$expectedStableId")
                .assertIsDisplayed()
                .assertTextContains("ورود به کلاس")
        } finally {
            db.close()
        }
    }
}
