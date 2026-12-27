package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.ClassSessionEntity
import com.example.data.LocalRepository
import com.example.domain.CalendarParserConfig
import com.example.domain.ClassSession
import com.example.domain.LmsCalendarParser
import com.example.domain.SessionStatus
import com.example.ui.isSessionEntryUrl
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class JoinFastCrossModuleTest {

    @Test
    fun `purgeInvalidLiveSessions keeps joinfuture and joinfast verbatim and drops testroom and malformed urls`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val futureUpper = "https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111AAAAAAAAAAAAAAAA"
            val fastLower = "https://lms3.ui.ac.ir/jaam/joinfast/2222222222222222bbbbbbbbbbbbbbbb/45678"
            val fastUpper = "https://lms3.ui.ac.ir/jaam/joinfast/3333333333333333CCCCCCCCCCCCCCCC/99"
            val entities = listOf(
                ClassSessionEntity("id_1", "درس ۱", 1000L, 0L, futureUpper, "", "SCHEDULED", false, false, false, true),
                ClassSessionEntity("id_2", "درس ۲", 2000L, 0L, fastLower, "", "SCHEDULED", false, false, false, true),
                ClassSessionEntity("id_3", "درس ۳", 3000L, 0L, fastUpper, "", "SCHEDULED", false, false, false, true),
                ClassSessionEntity("id_test", "جلسه تست", 4000L, 0L, "https://lms3.ui.ac.ir/jaam/testroom", "", "SCHEDULED", false, false, false, true),
                ClassSessionEntity("id_bad_hex", "لینک ناقص", 5000L, 0L, "https://lms3.ui.ac.ir/jaam/joinfast/short123/42", "", "SCHEDULED", false, false, false, true),
                ClassSessionEntity("id_bad_suffix", "پسوند بد", 6000L, 0L, "https://lms3.ui.ac.ir/jaam/joinfast/4444444444444444dddddddddddddddd/abc", "", "SCHEDULED", false, false, false, true),
                ClassSessionEntity("id_bad_future_num", "پسوند اضافه", 7000L, 0L, "https://lms3.ui.ac.ir/jaam/joinfuture/5555555555555555eeeeeeeeeeeeeeee/12", "", "SCHEDULED", false, false, false, true)
            )
            db.classSessionDao().upsertAll(entities)

            repo.purgeInvalidLiveSessions()

            val remaining = repo.getLiveSessions()
            assertEquals(3, remaining.size)
            assertEquals(listOf(futureUpper, fastLower, fastUpper), remaining.map { it.joinUrl })
        } finally {
            db.close()
        }
    }

    @Test
    fun `saveSyncedSessions migrates legacy joinfuture row to stable hex id with latest joinfast verbatim while preserving flags`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val hexUpper = "ABCDEF0123456789ABCDEF0123456789"
            val hexLower = hexUpper.lowercase()
            val stableId = LmsCalendarParser.stableSessionIdFromHex(hexLower)

            // Seed a legacy row whose ID was NOT derived from normalized hex
            db.classSessionDao().upsert(
                ClassSessionEntity(
                    id = "legacy_url_time_hash",
                    title = "الگوریتم",
                    startTimeMillis = 1000L,
                    endTimeMillis = 0L,
                    joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/$hexUpper",
                    sourceDateLabel = "یک‌شنبه - 6 دی ماه 1405",
                    status = SessionStatus.COMPLETED.name,
                    greetingSent = true,
                    closingSent = true,
                    isDryRun = false,
                    autoJoinEnabled = false
                )
            )

            // Re-sync with duplicate joinfuture + older joinfast + newer joinfast
            val olderFast = "https://lms3.ui.ac.ir/jaam/joinfast/$hexLower/101"
            val newerFast = "https://lms3.ui.ac.ir/jaam/joinfast/$hexUpper/202"
            repo.saveSyncedSessions(
                listOf(
                    ClassSession(stableId, "الگوریتم", 2000L, 0L, "https://lms3.ui.ac.ir/jaam/joinfuture/$hexLower"),
                    ClassSession(stableId, "الگوریتم", 2000L, 0L, olderFast),
                    ClassSession(stableId, "الگوریتم", 2000L, 0L, newerFast)
                )
            )

            val saved = repo.getLiveSessions()
            assertEquals(1, saved.size)
            val session = saved.single()
            assertEquals(stableId, session.id)
            assertEquals(newerFast, session.joinUrl)
            assertTrue(session.greetingSent)
            assertTrue(session.closingSent)
            assertFalse(session.autoJoinEnabled)
            assertEquals(SessionStatus.COMPLETED, session.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun `CalendarParserConfig default selectors and LoginDialogs isSessionEntryUrl accept both joinfuture and joinfast`() {
        val config = CalendarParserConfig()
        assertTrue(config.titleSelector.contains("a[href*='/jaam/joinfuture/']"))
        assertTrue(config.titleSelector.contains("a[href*='/jaam/joinfast/']"))
        assertTrue(config.linkSelector.contains("a[href*='/jaam/joinfuture/']"))
        assertTrue(config.linkSelector.contains("a[href*='/jaam/joinfast/']"))

        assertTrue(isSessionEntryUrl("https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF"))
        assertTrue(isSessionEntryUrl("https://lms3.ui.ac.ir/jaam/joinfast/0123456789abcdef0123456789abcdef/12345"))
        assertTrue(isSessionEntryUrl("https://lms3.ui.ac.ir/jaam/joinfast/0123456789ABCDEF0123456789ABCDEF/99"))
        assertFalse(isSessionEntryUrl("http://lms3.ui.ac.ir/jaam/joinfast/0123456789abcdef0123456789abcdef/12345"))
        assertFalse(isSessionEntryUrl("https://evil.example.com/jaam/joinfast/0123456789abcdef0123456789abcdef/12345"))
        assertFalse(isSessionEntryUrl("https://lms3.ui.ac.ir/pages/calendar/"))
    }
}
