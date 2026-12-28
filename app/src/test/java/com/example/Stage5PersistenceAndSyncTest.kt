package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.ClassSessionEntity
import com.example.data.LocalRepository
import com.example.domain.CalendarParseResult
import com.example.domain.ClassSession
import com.example.domain.LmsCalendarParser
import com.example.domain.LmsScheduleMerger
import com.example.domain.NodeRoomsParseResult
import com.example.domain.SessionStatus
import com.example.domain.TwoSourceMergeResult
import com.example.network.LmsSessionClient
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage5PersistenceAndSyncTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(
            File(relativePath),
            File("..", relativePath)
        )
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Test
    fun `deleteByIds removes only specified rows and leaves other rows intact`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val hexA = "1111111111111111aaaaaaaaaaaaaaaa"
            val hexB = "2222222222222222bbbbbbbbbbbbbbbb"
            val hexC = "3333333333333333cccccccccccccccc"
            db.classSessionDao().upsertAll(
                listOf(
                    ClassSessionEntity("id_a", "درس الف", 1000L, 5000L, "https://lms3.ui.ac.ir/jaam/joinfuture/$hexA", "", "SCHEDULED", false, false, false, true),
                    ClassSessionEntity("id_b", "درس ب", 2000L, 6000L, "https://lms3.ui.ac.ir/jaam/joinfast/$hexB/7", "", "SCHEDULED", true, false, false, true),
                    ClassSessionEntity("id_c", "درس ج", 3000L, 7000L, "https://lms3.ui.ac.ir/jaam/joinfuture/$hexC", "", "SCHEDULED", false, true, false, true)
                )
            )

            db.classSessionDao().deleteByIds(listOf("id_a", "id_c"))

            val remaining = db.classSessionDao().getLiveSessions()
            assertEquals(listOf("id_b"), remaining.map { it.id })
            assertTrue(remaining.single().greetingSent)
            assertEquals(6000L, remaining.single().endTimeMillis)
        } finally {
            db.close()
        }
    }

    @Test
    fun `saveSyncedSessions preserves existing endTimeMillis and joinfast URL and deletes only stale rows`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val hexKeep = "aaaa1111bbbb2222cccc3333dddd4444"
            val hexStale = "eeee5555ffff66660000777788889999"
            val keepId = LmsCalendarParser.stableSessionIdFromHex(hexKeep)
            val fastUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hexKeep/54321"
            val futureUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexKeep"

            db.classSessionDao().upsertAll(
                listOf(
                    ClassSessionEntity(
                        id = keepId,
                        title = "ساختمان داده",
                        startTimeMillis = 10_000L,
                        endTimeMillis = 16_000L,
                        joinUrl = fastUrl,
                        sourceDateLabel = "یک‌شنبه",
                        status = SessionStatus.SCHEDULED.name,
                        greetingSent = true,
                        closingSent = false,
                        isDryRun = false,
                        autoJoinEnabled = false
                    ),
                    ClassSessionEntity(
                        id = "stale_id",
                        title = "کلاس حذف‌شده",
                        startTimeMillis = 20_000L,
                        endTimeMillis = 26_000L,
                        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexStale",
                        sourceDateLabel = "دوشنبه",
                        status = SessionStatus.SCHEDULED.name,
                        greetingSent = false,
                        closingSent = false,
                        isDryRun = false,
                        autoJoinEnabled = true
                    )
                )
            )

            // Incoming sync tries to downgrade joinfast -> joinfuture and sends endTimeMillis = 0L
            repo.saveSyncedSessions(
                listOf(
                    ClassSession(
                        id = keepId,
                        title = "ساختمان داده",
                        startTimeMillis = 10_000L,
                        endTimeMillis = 0L,
                        joinUrl = futureUrl,
                        sourceDateLabel = "یک‌شنبه"
                    )
                )
            )

            val saved = repo.getLiveSessions()
            assertEquals(1, saved.size)
            val kept = saved.single()
            assertEquals(keepId, kept.id)
            assertEquals(fastUrl, kept.joinUrl)
            assertEquals(16_000L, kept.endTimeMillis)
            assertTrue(kept.greetingSent)
            assertFalse(kept.autoJoinEnabled)
        } finally {
            db.close()
        }
    }

    @Test
    fun `saveSyncedSessions incoming dedup preserves endTimeMillis and never downgrades joinfast`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val hex = "1234567890abcdef1234567890abcdef"
            val id = LmsCalendarParser.stableSessionIdFromHex(hex)
            val fastUrl = "https://lms3.ui.ac.ir/jaam/joinfast/$hex/77"
            val futureUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hex"

            repo.saveSyncedSessions(
                listOf(
                    ClassSession(id, "مدارهای منطقی", 10_000L, 15_400L, fastUrl),
                    ClassSession(id, "مدارهای منطقی", 10_000L, 0L, futureUrl)
                )
            )

            val saved = repo.getLiveSessions().single()
            assertEquals(fastUrl, saved.joinUrl)
            assertEquals(15_400L, saved.endTimeMillis)
        } finally {
            db.close()
        }
    }

    @Test
    fun `AppDatabase wraps saveSyncedSessions and purgeInvalidLiveSessions fully in transaction using deleteByIds`() {
        val source = resolveProjectFile("app/src/main/java/com/example/data/AppDatabase.kt").readText()
        val saveStart = source.indexOf("suspend fun saveSyncedSessions(")
        val saveEnd = source.indexOf("suspend fun updateSessionStatus(")
        val saveBody = source.substring(saveStart, saveEnd)
        assertTrue(saveBody.contains("db.withTransaction {"))
        assertTrue(saveBody.indexOf("db.withTransaction {") < saveBody.indexOf("getLiveSessions()"))
        assertTrue(saveBody.contains("deleteByIds("))
        assertFalse(saveBody.contains("clearLiveSessions()"))

        val purgeStart = source.indexOf("suspend fun purgeInvalidLiveSessions(")
        val purgeEnd = source.indexOf("suspend fun clearAllSessions(")
        val purgeBody = source.substring(purgeStart, purgeEnd)
        assertTrue(purgeBody.contains("db.withTransaction {"))
        assertTrue(purgeBody.indexOf("db.withTransaction {") < purgeBody.indexOf("getLiveSessions()"))
        assertTrue(purgeBody.contains("deleteByIds("))
        assertFalse(purgeBody.contains("clearLiveSessions()"))
    }

    @Test
    fun `LmsCalendarParser records rejected sample with href prefix first and caps at 160 chars`() {
        val html = """
            <html dir="rtl">
              <body>
                <main>
                  <h4>یک‌شنبه - 6 دی ماه 1405</h4>
                  <a href="/jaam/joinfuture/short123">«درس با لینک ناقص و عنوان طولانی برای تست محدودیت طول نمونه ردشده در تشخیص مشکل-جلسه 2» شروع از ساعت 10:00 در کلاس 2</a>
                </main>
              </body>
            </html>
        """.trimIndent()

        val result = LmsCalendarParser().parse(html)
        assertTrue(result is CalendarParseResult.ParseError)
        val sample = (result as CalendarParseResult.ParseError).diagnostics.firstRejectedSample
        assertTrue("Rejected sample must start with href=, got: $sample", sample.startsWith("href="))
        assertTrue(sample.contains("/jaam/joinfuture/short123"))

        val longText = "href=/jaam/joinfast/test | " + "آ".repeat(200)
        val sanitized = LmsCalendarParser().sanitizeRejectedSample(longText)
        assertEquals(160, sanitized.length)
        assertTrue(sanitized.startsWith("href=/jaam/joinfast/test"))
    }

    @Test
    fun `LmsScheduleMerger populates PartialFailure diagnosticSummary`() {
        val calErr = LmsScheduleMerger.mergeResults(
            CalendarParseResult.ParseError("خطای تقویم", "cal_diag_summary"),
            NodeRoomsParseResult.SessionExpired("نشست منقضی")
        ) as TwoSourceMergeResult.PartialFailure
        assertEquals("cal_diag_summary", calErr.diagnosticSummary)

        val validCal = CalendarParseResult.Success(
            sessions = listOf(
                ClassSession("id1", "درس", 1000L, 2000L, "https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa")
            ),
            strategyUsed = "ui-lms-jaam-strict",
            emptyDaysFound = 0,
            dayHeadersFound = 1
        )
        val nrErr = LmsScheduleMerger.mergeResults(
            validCal,
            NodeRoomsParseResult.ParseError("خطای noderooms", "nr_diag_summary")
        ) as TwoSourceMergeResult.PartialFailure
        assertEquals("nr_diag_summary", nrErr.diagnosticSummary)

        val calExpired = LmsScheduleMerger.mergeResults(
            CalendarParseResult.SessionExpired("نشست تقویم منقضی شد"),
            NodeRoomsParseResult.SessionExpired("نشست noderooms منقضی شد")
        ) as TwoSourceMergeResult.PartialFailure
        assertTrue(calExpired.isSessionExpired)
        assertEquals("نشست تقویم منقضی شد", calExpired.diagnosticSummary)
    }

    @Test
    fun `LoginFlowException preserves exact wrong password message and diagnostics through merge client`() = runTest {
        val client = LmsSessionClient()
        val wrongPassMsg = "نام کاربری یا رمز عبور LMS نادرست است."
        val diag = "login_http=200; form=invalid_credentials"

        val thrownResult = client.fetchAndParseMergedScheduleWith {
            throw LmsSessionClient.LoginFlowException(
                reasonFa = wrongPassMsg,
                diagnostics = diag,
                isNeedsInteractive = false
            )
        }
        assertTrue(thrownResult is TwoSourceMergeResult.PartialFailure)
        val thrownFail = thrownResult as TwoSourceMergeResult.PartialFailure
        assertEquals("لاگین", thrownFail.failedSourceFa)
        assertEquals(wrongPassMsg, thrownFail.reasonFa)
        assertEquals(diag, thrownFail.diagnosticSummary)
        assertFalse(thrownFail.isSessionExpired)

        val wrappedResult = client.fetchAndParseMergedScheduleWith {
            Pair(
                Result.failure(
                    LmsSessionClient.LoginFlowException(
                        reasonFa = wrongPassMsg,
                        diagnostics = diag,
                        isNeedsInteractive = true
                    )
                ),
                Result.failure(
                    LmsSessionClient.LoginFlowException(
                        reasonFa = wrongPassMsg,
                        diagnostics = diag,
                        isNeedsInteractive = true
                    )
                )
            )
        }
        assertTrue(wrappedResult is TwoSourceMergeResult.PartialFailure)
        val wrappedFail = wrappedResult as TwoSourceMergeResult.PartialFailure
        assertEquals("لاگین", wrappedFail.failedSourceFa)
        assertEquals(wrongPassMsg, wrappedFail.reasonFa)
        assertEquals(diag, wrappedFail.diagnosticSummary)
        assertTrue(wrappedFail.isSessionExpired)

        val genericIoResult = client.fetchAndParseMergedScheduleWith {
            throw IOException("socket reset")
        } as TwoSourceMergeResult.PartialFailure
        assertTrue(genericIoResult.diagnosticSummary.contains("IOException"))
    }

    @Test
    fun `MainViewModel guards refreshSchedule against duplicate clicks and clears message flags on logout`() {
        val source = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        assertTrue(source.contains("private var refreshJob: Job? = null"))

        val refreshStart = source.indexOf("fun refreshSchedule(")
        val refreshEnd = source.indexOf("fun parseCapturedWebViewCalendar(")
        val refreshBody = source.substring(refreshStart, refreshEnd)
        assertTrue(refreshBody.contains("if (refreshJob?.isActive == true || _syncState.value is SyncBannerState.Syncing) return"))
        assertTrue(refreshBody.contains("refreshJob = viewModelScope.launch"))

        val logoutStart = source.indexOf("fun logoutAndClearAllData()")
        val logoutEnd = source.indexOf("companion object")
        val logoutBody = source.substring(logoutStart, logoutEnd)
        assertTrue(logoutBody.contains("container.repository.clearMessageFlags()"))
    }
}
