package com.example

import android.app.AlarmManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.work.Configuration
import androidx.work.WorkManager
import com.example.data.AppDatabase
import com.example.data.LocalRepository
import com.example.domain.ClassSession
import com.example.domain.MessageDecision
import com.example.domain.MessageKind
import com.example.domain.MessageTriggerEngine
import com.example.domain.SessionStatus
import com.example.scheduler.BootCompletedReceiver
import com.example.scheduler.ClassScheduler
import com.example.service.ClassAssistantService
import com.example.session.BbbAutomationScripts
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ClassSchedulerAndAuditTest {

    private fun makeSession(
        id: String = "cls_test_1",
        start: Long,
        end: Long,
        status: SessionStatus = SessionStatus.SCHEDULED,
        autoJoinEnabled: Boolean = true,
        isDryRun: Boolean = false
    ) = ClassSession(
        id = id,
        title = "درس آزمایشی",
        startTimeMillis = start,
        endTimeMillis = end,
        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF",
        status = status,
        autoJoinEnabled = autoJoinEnabled,
        isDryRun = isDryRun
    )

    @Test
    fun `computeAlarmTriggerMillis schedules future class 3 minutes early`() {
        val now = 1_700_000_000_000L
        val session = makeSession(start = now + 30 * 60_000L, end = now + 120 * 60_000L)

        val trigger = ClassScheduler.computeAlarmTriggerMillis(session, now)
        assertEquals(now + 27 * 60_000L, trigger)
    }

    @Test
    fun `computeAlarmTriggerMillis fires soon when inside pre-join or grace window`() {
        val now = 1_700_000_000_000L

        val imminent = makeSession(start = now + 60_000L, end = now + 90 * 60_000L)
        assertEquals(now + 5_000L, ClassScheduler.computeAlarmTriggerMillis(imminent, now))

        val justStarted = makeSession(start = now - 5 * 60_000L, end = 0L)
        assertEquals(now + 5_000L, ClassScheduler.computeAlarmTriggerMillis(justStarted, now))
    }

    @Test
    fun `computeAlarmTriggerMillis never schedules immediate alarm for past classes`() {
        val now = 1_700_000_000_000L

        // Class started 2 hours ago with unknown end time (the reported bug!)
        val pastUnknownEnd = makeSession(start = now - 2 * 60 * 60_000L, end = 0L)
        assertNull(ClassScheduler.computeAlarmTriggerMillis(pastUnknownEnd, now))

        // Class started 11 minutes ago (outside 10-min grace window) even if end is still in the future
        val pastBeyondGrace = makeSession(start = now - 11 * 60_000L, end = now + 60 * 60_000L)
        assertNull(ClassScheduler.computeAlarmTriggerMillis(pastBeyondGrace, now))

        // Exactly at grace boundary
        val atGraceBoundary = makeSession(
            start = now - ClassScheduler.LATE_JOIN_GRACE_MILLIS,
            end = now + 60 * 60_000L
        )
        assertNull(ClassScheduler.computeAlarmTriggerMillis(atGraceBoundary, now))

        // Ended class
        val ended = makeSession(start = now - 60 * 60_000L, end = now - 60_000L)
        assertNull(ClassScheduler.computeAlarmTriggerMillis(ended, now))
    }

    @Test
    fun `computeAlarmTriggerMillis skips disabled, dry-run, completed, cancelled, and zero-start sessions`() {
        val now = 1_700_000_000_000L
        val futureStart = now + 60 * 60_000L

        assertNull(ClassScheduler.computeAlarmTriggerMillis(makeSession(start = futureStart, end = 0L, autoJoinEnabled = false), now))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(makeSession(start = futureStart, end = 0L, isDryRun = true), now))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(makeSession(start = futureStart, end = 0L, status = SessionStatus.COMPLETED), now))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(makeSession(start = futureStart, end = 0L, status = SessionStatus.CANCELLED), now))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(makeSession(start = 0L, end = 0L), now))
    }

    @Test
    fun `scheduleAllUpcoming skips past classes and per-class unchecked sessions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        val now = System.currentTimeMillis()
        val pastClass = makeSession(id = "past_1", start = now - 2 * 60 * 60_000L, end = 0L)
        val optedOut = makeSession(id = "optout_1", start = now + 60 * 60_000L, end = 0L, autoJoinEnabled = false)
        val validFuture = makeSession(id = "future_1", start = now + 60 * 60_000L, end = 0L, autoJoinEnabled = true)

        val summary = ClassScheduler.scheduleAllUpcoming(
            context = context,
            sessions = listOf(pastClass, optedOut, validFuture),
            autoJoinEnabled = true,
            enqueueBackupWorker = false
        )
        assertEquals(1, summary.scheduledCount)
        assertNull(ClassScheduler.snapshotFlow.value.entries["past_1"])
        assertNull(ClassScheduler.snapshotFlow.value.entries["optout_1"])
        assertNotNull(ClassScheduler.snapshotFlow.value.entries["future_1"])
    }

    @Test
    fun `stableRequestCode is deterministic non-negative and distinct and dataUri identifies class`() {
        val rc1a = ClassScheduler.stableRequestCode("class_alpha")
        val rc1b = ClassScheduler.stableRequestCode("class_alpha")
        val rc2 = ClassScheduler.stableRequestCode("class_beta")

        assertEquals(rc1a, rc1b)
        assertTrue(rc1a >= 0)
        assertTrue(rc2 >= 0)
        assertNotEquals(rc1a, rc2)

        val uri = ClassScheduler.buildAlarmDataUri("class_alpha")
        assertEquals("uilms", uri.scheme)
        assertEquals("alarm", uri.host)
        assertTrue(uri.toString().contains("class_alpha"))
    }

    @Test
    fun `ClassAssistantService creates both foreground and high-priority alert channels and posts fallback alert`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        assertNotEquals(ClassAssistantService.CHANNEL_ID, ClassAssistantService.ALERT_CHANNEL_ID)

        ClassAssistantService.ensureNotificationChannel(context)
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

        val fgChannel = nm.getNotificationChannel(ClassAssistantService.CHANNEL_ID)
        val alertChannel = nm.getNotificationChannel(ClassAssistantService.ALERT_CHANNEL_ID)
        assertNotNull(fgChannel)
        assertNotNull(alertChannel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, fgChannel.importance)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, alertChannel.importance)

        val openIntent = ClassAssistantService.buildSessionOpenIntent(
            context = context,
            classId = "cls_42",
            classTitle = "الگوریتم",
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF",
            startTimeMillis = 1234L,
            endTimeMillis = 5678L,
            isManualMode = true
        )
        assertEquals("cls_42", openIntent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID))
        assertEquals("الگوریتم", openIntent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE))
        assertEquals(1234L, openIntent.getLongExtra(ClassScheduler.EXTRA_START_TIME, 0L))
        assertEquals(5678L, openIntent.getLongExtra(ClassScheduler.EXTRA_END_TIME, 0L))
        assertTrue(openIntent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, false))

        ClassAssistantService.postHighPrioritySessionAlert(
            context = context,
            classId = "cls_42",
            classTitle = "الگوریتم",
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF",
            startTimeMillis = 1234L,
            endTimeMillis = 5678L,
            isManualMode = false,
            messageText = "شروع خودکار مسدود شد"
        )
        val shadowNm = Shadows.shadowOf(nm)
        val alertNotification = shadowNm.getNotification(ClassAssistantService.ALERT_NOTIFICATION_ID)
        assertNotNull(alertNotification)
        assertEquals(ClassAssistantService.ALERT_CHANNEL_ID, alertNotification.channelId)

        ClassAssistantService.stop(context)
        assertFalse(ClassAssistantService.activeState.value.isRunning)
    }

    @Test
    fun `BootCompletedReceiver declares boot, update, exact alarm, time, and timezone intents`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val requiredActions = listOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED
        )
        val receiverName = BootCompletedReceiver::class.java.name
        for (action in requiredActions) {
            val matches = pm.queryBroadcastReceivers(Intent(action).setPackage(context.packageName), 0)
            assertTrue(
                "Missing receiver declaration for action: $action",
                matches.any { it.activityInfo.name == receiverName }
            )
        }
    }

    @Test
    fun `INSTALL_CHAT_OBSERVER_JS guards missing body and resets flag on error`() {
        val js = BbbAutomationScripts.INSTALL_CHAT_OBSERVER_JS
        assertTrue(js.contains("if (!document.body)"))
        assertTrue(js.contains("try {"))
        assertTrue(js.contains("catch (e)"))
        assertTrue(js.contains("window.__uiLmsChatObserverInstalled = false"))
    }

    @Test
    fun `saveSyncedSessions preserves autoJoinEnabled opt-out across background resync`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            val repo = LocalRepository(db)
            val original = makeSession(id = "cls_sync_keep", start = 10_000L, end = 20_000L, autoJoinEnabled = true)
            repo.saveSyncedSessions(listOf(original))
            repo.setSessionAutoJoin("cls_sync_keep", false)

            // Fresh sync returns default autoJoinEnabled = true
            repo.saveSyncedSessions(listOf(original.copy(autoJoinEnabled = true)))
            val reloaded = repo.getSessionById("cls_sync_keep")
            assertNotNull(reloaded)
            assertFalse(reloaded!!.autoJoinEnabled)
        } finally {
            db.close()
        }
    }

    @Test
    fun `MessageTriggerEngine rollbackUnsent allows retry after genuine send failure without losing closing`() {
        assertEquals("سلام استاد وقتتون بخیر", MessageTriggerEngine.GREETING_MESSAGE)
        assertEquals("خسته نباشید استاد", MessageTriggerEngine.CLOSING_MESSAGE)

        val engine = MessageTriggerEngine(classId = "cls_rb", endTimeMillis = 50_000L)

        // Greeting fails -> rollback -> retry succeeds once
        val g1 = engine.onSessionConnected(greetingEnabled = true) as MessageDecision.Send
        assertEquals(MessageKind.GREETING, g1.kind)
        engine.rollbackUnsent(MessageKind.GREETING)
        val g2 = engine.onSessionConnected(greetingEnabled = true) as MessageDecision.Send
        assertEquals("سلام استاد وقتتون بخیر", g2.text)
        assertTrue(engine.onSessionConnected(greetingEnabled = true) is MessageDecision.DuplicateBlocked)

        // Closing by chat fails -> rollback -> closing by time succeeds once
        val c1 = engine.onChatMessageReceived("m_close", "دانشجو", "خسته نباشید", false, greetingEnabled = true) as MessageDecision.Send
        assertEquals(MessageKind.CLOSING_BY_CHAT, c1.kind)
        engine.rollbackUnsent(c1.kind)
        val c2 = engine.onClockTick(nowMillis = 50_000L, greetingEnabled = true) as MessageDecision.Send
        assertEquals(MessageKind.CLOSING_BY_TIME, c2.kind)
        assertEquals("خسته نباشید استاد", c2.text)
        assertTrue(engine.onClockTick(nowMillis = 60_000L, greetingEnabled = true) is MessageDecision.DuplicateBlocked)
    }

    @Test
    fun `MIGRATION_1_2 adds autoJoinEnabled defaulting to 1`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dbName = "migration_test_v1_v2.db"
        context.deleteDatabase(dbName)
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(dbName)
            .callback(object : SupportSQLiteOpenHelper.Callback(1) {
                override fun onCreate(db: androidx.sqlite.db.SupportSQLiteDatabase) {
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
                            isDryRun INTEGER NOT NULL
                        )
                        """.trimIndent()
                    )
                    db.execSQL(
                        "INSERT INTO class_sessions VALUES ('s1', 'درس', 1000, 2000, 'https://lms3.ui.ac.ir/jaam/joinfuture/0123456789ABCDEF0123456789ABCDEF', '', 'SCHEDULED', 0, 0, 0)"
                    )
                }

                override fun onUpgrade(db: androidx.sqlite.db.SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        val helper = FrameworkSQLiteOpenHelperFactory().create(config)
        val db = helper.writableDatabase
        try {
            AppDatabase.MIGRATION_1_2.migrate(db)
            db.query("SELECT autoJoinEnabled FROM class_sessions WHERE id = 's1'").use { cursor ->
                assertTrue(cursor.moveToFirst())
                assertEquals(1, cursor.getInt(0))
            }
        } finally {
            db.close()
            helper.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun `wake-up test schedules 2-minute exact alarm targeting testroom without affecting real class alarms`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        if (!WorkManager.isInitialized()) {
            WorkManager.initialize(context, Configuration.Builder().build())
        }
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val shadowAm = Shadows.shadowOf(am)
        shadowAm.scheduledAlarms.clear()

        val now = System.currentTimeMillis()
        val realSession = makeSession(id = "real_keep_1", start = now + 60 * 60_000L, end = 0L)
        ClassScheduler.scheduleAllUpcoming(
            context = context,
            sessions = listOf(realSession),
            autoJoinEnabled = true,
            enqueueBackupWorker = false
        )
        assertEquals(1, shadowAm.scheduledAlarms.size)

        val snap = ClassScheduler.scheduleWakeUpTest(context = context, nowMillis = now)
        assertEquals(com.example.scheduler.WakeTestStatus.SCHEDULED, snap.status)
        assertEquals(now + ClassScheduler.WAKE_TEST_DELAY_MILLIS, snap.triggerAtMillis)
        assertEquals(2, shadowAm.scheduledAlarms.size)

        val wakeAlarm = shadowAm.scheduledAlarms.firstOrNull {
            val intent = Shadows.shadowOf(it.operation).savedIntent
            intent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID) == ClassScheduler.WAKE_TEST_CLASS_ID
        }
        assertNotNull(wakeAlarm)
        val savedIntent = Shadows.shadowOf(wakeAlarm!!.operation).savedIntent
        assertEquals(
            com.example.domain.LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL,
            savedIntent.getStringExtra(ClassScheduler.EXTRA_JOIN_URL)
        )
        assertFalse(savedIntent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, true))

        // Cancelling wake-up test removes only the test alarm and preserves real class alarm
        assertTrue(ClassScheduler.cancelWakeUpTest(context))
        assertEquals(com.example.scheduler.WakeTestStatus.CANCELLED, ClassScheduler.wakeTestFlow.value.status)
        assertEquals(1, shadowAm.scheduledAlarms.size)
        assertFalse(ClassScheduler.cancelWakeUpTest(context))

        // Terminal CANCELLED status must never be overwritten
        ClassScheduler.recordWakeTestOutcome(
            context = context,
            status = com.example.scheduler.WakeTestStatus.SUCCEEDED,
            detailFa = "باید رد شود"
        )
        assertEquals(com.example.scheduler.WakeTestStatus.CANCELLED, ClassScheduler.refreshWakeTestSnapshot(context).status)

        // Outcome persistence survives refreshWakeTestSnapshot on a fresh run
        val freshRun = ClassScheduler.scheduleWakeUpTest(context)
        assertTrue(ClassScheduler.tryRecordWakeTestOutcome(
            context = context,
            runId = freshRun.runId,
            status = com.example.scheduler.WakeTestStatus.SUCCEEDED,
            detailFa = "موفق: تست کامل شد"
        ))
        val reloaded = ClassScheduler.refreshWakeTestSnapshot(context)
        assertEquals(com.example.scheduler.WakeTestStatus.SUCCEEDED, reloaded.status)
        assertEquals("موفق: تست کامل شد", reloaded.detailFa)
        ClassScheduler.cancelWakeUpTest(context)
    }

    @Test
    fun `manifest declares USE_FULL_SCREEN_INTENT and SessionActivity enables showWhenLocked and turnScreenOn`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS
        )
        val permissions = pkgInfo.requestedPermissions?.toSet().orEmpty()
        assertTrue(
            "USE_FULL_SCREEN_INTENT must be declared in AndroidManifest.xml",
            permissions.contains(android.Manifest.permission.USE_FULL_SCREEN_INTENT)
        )
        assertTrue(
            "SCHEDULE_EXACT_ALARM must be declared in AndroidManifest.xml",
            permissions.contains(android.Manifest.permission.SCHEDULE_EXACT_ALARM)
        )
        assertTrue(
            "WAKE_LOCK must be declared in AndroidManifest.xml",
            permissions.contains(android.Manifest.permission.WAKE_LOCK)
        )

        val manifestFile = java.io.File("src/main/AndroidManifest.xml")
        val manifestText = if (manifestFile.exists()) {
            manifestFile.readText()
        } else {
            java.io.File("app/src/main/AndroidManifest.xml").readText()
        }
        assertTrue(manifestText.contains("""android:name=".session.SessionActivity""""))
        assertTrue(manifestText.contains("""android:showWhenLocked="true""""))
        assertTrue(manifestText.contains("""android:turnScreenOn="true""""))
    }

    @Test
    fun `alarm notification uses public high-importance channel with fullScreenIntent targeting SessionActivity`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notification = ClassAssistantService.buildFullScreenAlarmNotification(
            context = context,
            classId = ClassScheduler.WAKE_TEST_CLASS_ID,
            classTitle = ClassScheduler.WAKE_TEST_TITLE,
            joinUrl = com.example.domain.LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL,
            startTimeMillis = 12345L,
            endTimeMillis = 0L,
            isManualMode = false,
            messageText = "زمان کلاس فرا رسید"
        )
        assertEquals(ClassAssistantService.ALERT_CHANNEL_ID, notification.channelId)
        assertEquals(android.app.Notification.CATEGORY_ALARM, notification.category)
        assertEquals(android.app.Notification.VISIBILITY_PUBLIC, notification.visibility)
        assertNotNull("fullScreenIntent must be set for lock-screen wake launch", notification.fullScreenIntent)

        val fsiIntent = Shadows.shadowOf(notification.fullScreenIntent).savedIntent
        assertEquals(
            com.example.session.SessionActivity::class.java.name,
            fsiIntent.component?.className
        )
        assertEquals(ClassScheduler.WAKE_TEST_CLASS_ID, fsiIntent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID))
        assertEquals(
            com.example.domain.LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL,
            fsiIntent.getStringExtra(ClassScheduler.EXTRA_JOIN_URL)
        )
        assertFalse(fsiIntent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, true))

        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val alertChannel = nm.getNotificationChannel(ClassAssistantService.ALERT_CHANNEL_ID)
        assertNotNull(alertChannel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, alertChannel.importance)
        assertEquals(android.app.Notification.VISIBILITY_PUBLIC, alertChannel.lockscreenVisibility)

        ClassAssistantService.postFullScreenAlarmNotification(
            context = context,
            classId = ClassScheduler.WAKE_TEST_CLASS_ID,
            classTitle = ClassScheduler.WAKE_TEST_TITLE,
            joinUrl = com.example.domain.LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL,
            startTimeMillis = 12345L,
            endTimeMillis = 0L,
            isManualMode = false,
            messageText = "زمان کلاس فرا رسید"
        )
        assertNotNull(Shadows.shadowOf(nm).getNotification(ClassAssistantService.ALERT_NOTIFICATION_ID))
        ClassAssistantService.cancelAlarmAlert(context)
        assertNull(Shadows.shadowOf(nm).getNotification(ClassAssistantService.ALERT_NOTIFICATION_ID))

        ClassScheduler.refreshSnapshot(context, autoJoinEnabled = true)
        assertEquals(
            ClassScheduler.canUseFullScreenIntent(context),
            ClassScheduler.snapshotFlow.value.fullScreenIntentGranted
        )
    }
}
