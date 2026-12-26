package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.LocalRepository
import com.example.domain.ClassSession
import com.example.domain.SessionStatus
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.scheduler.ClassScheduler
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @Test
    fun `app name matches Persian title`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertEquals("دستیار کلاس LMS", context.getString(R.string.app_name))
    }

    @Test
    fun `resyncing schedule preserves greeting and closing sent flags`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val original = ClassSession(
                id = "cls_persist_1",
                title = "ریاضی مهندسی",
                startTimeMillis = 1_000L,
                endTimeMillis = 5_000L,
                joinUrl = "https://vc.ui.ac.ir/bbb/math",
                status = SessionStatus.ACTIVE_LISTENING
            )
            repo.saveSyncedSessions(listOf(original))
            repo.markGreetingSent("cls_persist_1")

            // Simulate fresh calendar parse returning greetingSent = false
            repo.saveSyncedSessions(listOf(original.copy(greetingSent = false, status = SessionStatus.SCHEDULED)))
            val reloaded = repo.getSessionById("cls_persist_1")
            assertTrue(reloaded?.greetingSent == true)
            assertEquals(SessionStatus.ACTIVE_LISTENING, reloaded?.status)
        } finally {
            db.close()
        }
    }

    @Test
    fun `scheduler registers upcoming joinfuture session and persists snapshot`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        val now = System.currentTimeMillis()
        val futureSession = ClassSession(
            id = "cls_future_1",
            title = "ورزش 1 برادران 11-جلسه 15",
            startTimeMillis = now + 3_600_000L,
            endTimeMillis = now + 9_000_000L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb",
            status = SessionStatus.SCHEDULED
        )

        val summary = ClassScheduler.scheduleAllUpcoming(
            context = context,
            sessions = listOf(futureSession),
            autoJoinEnabled = true
        )
        assertEquals(1, summary.scheduledCount)

        // Verify persisted snapshot survives refreshSnapshot with 3-minute pre-join lead time
        ClassScheduler.refreshSnapshot(context, autoJoinEnabled = true)
        val entry = ClassScheduler.snapshotFlow.value.entries["cls_future_1"]
        assertNotNull(entry)
        assertEquals(futureSession.startTimeMillis - ClassScheduler.PRE_JOIN_LEAD_MILLIS, entry?.triggerAtMillis)

        // Manual mode (autoJoinEnabled = false) cancels automatic join alarms
        val manualSummary = ClassScheduler.scheduleAllUpcoming(
            context = context,
            sessions = listOf(futureSession),
            autoJoinEnabled = false
        )
        assertEquals(0, manualSummary.scheduledCount)
        assertTrue(ClassScheduler.snapshotFlow.value.entries.isEmpty())
    }

    @Test
    fun `resyncing completely wipes old wrong menu sessions from database`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val staleMenuItems = listOf(
                ClassSession("old_logout", "خروج", 1_000L, 2_000L, "https://lms3.ui.ac.ir/logout"),
                ClassSession("old_notice", "اطلاعیه ها", 1_000L, 2_000L, "https://lms3.ui.ac.ir/pages/notices/"),
                ClassSession("old_help", "راهنمای سامانه", 1_000L, 2_000L, "https://lms3.ui.ac.ir/pages/help/")
            )
            repo.saveSyncedSessions(staleMenuItems)
            assertEquals(3, repo.getLiveSessions().size)

            val realSession = ClassSession(
                id = "real_1",
                title = "ورزش 1 برادران 11-جلسه 15",
                startTimeMillis = 5_000L,
                endTimeMillis = 0L,
                joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/2222222222222222bbbbbbbbbbbbbbbb"
            )
            repo.saveSyncedSessions(listOf(realSession))
            val saved = repo.getLiveSessions()
            assertEquals(1, saved.size)
            assertEquals("real_1", saved.first().id)
            assertEquals(0L, saved.first().endTimeMillis)
        } finally {
            db.close()
        }
    }

    @Test
    fun `scheduler handles session with unknown endTimeMillis cleanly`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        val now = System.currentTimeMillis()
        val openEndedSession = ClassSession(
            id = "cls_open_end",
            title = "اندیشه اسلامی 1-جلسه 12",
            startTimeMillis = now + 7_200_000L,
            endTimeMillis = 0L,
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/1111111111111111aaaaaaaaaaaaaaaa"
        )
        val summary = ClassScheduler.scheduleAllUpcoming(
            context = context,
            sessions = listOf(openEndedSession),
            autoJoinEnabled = true
        )
        assertEquals(1, summary.scheduledCount)
        assertNotNull(ClassScheduler.snapshotFlow.value.entries["cls_open_end"])
    }
}

