package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.domain.ClassSession
import com.example.domain.NodeRoomSessionState
import com.example.domain.OngoingSessionPolicy
import com.example.domain.ServerClock
import com.example.domain.SessionStatus
import com.example.domain.UserAttendanceStatus
import com.example.scheduler.BootCompletedReceiver
import com.example.scheduler.ClassScheduler
import com.example.service.ClassAssistantService
import android.content.Intent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage7ClockSchedulerAndGuardTest {

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    private fun formatHttpDate(epochMillis: Long): String {
        val fmt = SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("GMT")
        }
        return fmt.format(Date(epochMillis))
    }

    private fun validLiveSession(
        id: String,
        startMillis: Long,
        endMillis: Long,
        status: SessionStatus = SessionStatus.SCHEDULED,
        userStatus: UserAttendanceStatus = UserAttendanceStatus.IDLE,
        serverStatus: NodeRoomSessionState = NodeRoomSessionState.LIVE_NOW,
        autoJoinEnabled: Boolean = true,
        isDryRun: Boolean = false
    ): ClassSession = ClassSession(
        id = id,
        title = "کلاس تست $id",
        startTimeMillis = startMillis,
        endTimeMillis = endMillis,
        joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/aaaa1111bbbb2222cccc3333dddd4444/99",
        autoJoinEnabled = autoJoinEnabled,
        status = status,
        userStatus = userStatus,
        serverStatus = serverStatus,
        isDryRun = isDryRun
    )

    @Test
    fun `ServerClock rejects over 24h offset on header and restore and guards over 1h jump`() {
        val baseDeviceMillis = 1_760_000_000_000L // fixed valid UTC time (2025)
        val clock = ServerClock { baseDeviceMillis }

        // 1) Initial sync +2h succeeds
        assertTrue(clock.updateFromDateHeader(formatHttpDate(baseDeviceMillis + 2 * 3_600_000L), baseDeviceMillis))
        assertTrue(clock.isSynced())
        assertEquals(2 * 3_600_000L, clock.currentOffsetMillis())

        // 2) Reject > 24h offset while synced (keeps +2h)
        assertFalse(clock.updateFromDateHeader(formatHttpDate(baseDeviceMillis + 25 * 3_600_000L), baseDeviceMillis))
        assertEquals(2 * 3_600_000L, clock.currentOffsetMillis())

        // 3) Reject > 1h jump relative to already-synced +2h (e.g., +4h is a 2h jump)
        assertFalse(clock.updateFromDateHeader(formatHttpDate(baseDeviceMillis + 4 * 3_600_000L), baseDeviceMillis))
        assertEquals(2 * 3_600_000L, clock.currentOffsetMillis())

        // 4) Accept jump <= 1h (+2h45m is a 45m delta)
        assertTrue(clock.updateFromDateHeader(formatHttpDate(baseDeviceMillis + (2 * 60 + 45) * 60_000L), baseDeviceMillis))
        assertEquals((2 * 60 + 45) * 60_000L, clock.currentOffsetMillis())

        // 5) Reset allows accepting a new offset > 1h away (e.g., +5h)
        clock.resetToDeviceClock()
        assertFalse(clock.isSynced())
        assertEquals(0L, clock.currentOffsetMillis())
        assertTrue(clock.updateFromDateHeader(formatHttpDate(baseDeviceMillis + 5 * 3_600_000L), baseDeviceMillis))
        assertEquals(5 * 3_600_000L, clock.currentOffsetMillis())

        // 6) Reject > 24h offset on restoreOffset (resets to unsynced 0)
        clock.restoreOffset(ServerClock.MAX_OFFSET_MILLIS + 60_000L, markSynced = true)
        assertFalse(clock.isSynced())
        assertEquals(0L, clock.currentOffsetMillis())
        assertEquals(0L, clock.lastSyncedAtDeviceMillis())

        // 7) Reject > 24h offset from unsynced state
        assertFalse(clock.updateFromDateHeader(formatHttpDate(baseDeviceMillis - 25 * 3_600_000L), baseDeviceMillis))
        assertFalse(clock.isSynced())
    }

    @Test
    fun `OngoingSessionPolicy blocks early LIVE_NOW over 30m and ERROR statuses`() {
        val now = 1_760_000_000_000L

        val tooEarly = validLiveSession(
            id = "too_early",
            startMillis = now + 31 * 60_000L,
            endMillis = now + 120 * 60_000L
        )
        assertNull(
            OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                sessions = listOf(tooEarly),
                globalAutoJoinEnabled = true,
                nowMillis = now
            )
        )

        val withinWindow = validLiveSession(
            id = "within_30m",
            startMillis = now + 25 * 60_000L,
            endMillis = now + 120 * 60_000L
        )
        assertEquals(
            "within_30m",
            OngoingSessionPolicy.findOngoingAutoJoinCandidate(
                sessions = listOf(withinWindow),
                globalAutoJoinEnabled = true,
                nowMillis = now
            )?.id
        )

        val userError = validLiveSession(
            id = "user_err",
            startMillis = now - 5 * 60_000L,
            endMillis = now + 60 * 60_000L,
            userStatus = UserAttendanceStatus.ERROR
        )
        val sessionError = validLiveSession(
            id = "session_err",
            startMillis = now - 5 * 60_000L,
            endMillis = now + 60 * 60_000L,
            status = SessionStatus.ERROR
        )
        val result = OngoingSessionPolicy.findOngoingAutoJoinCandidate(
            sessions = listOf(userError, sessionError),
            globalAutoJoinEnabled = true,
            nowMillis = now
        )
        assertNull(result)
    }

    @Test
    fun `ClassScheduler rejects ACTIVE_LISTENING and JOINING and reports skipReasons accurately`() {
        val app = ApplicationProvider.getApplicationContext<LmsAssistantApp>()
        val deviceNow = 1_760_000_000_000L
        val futureStart = deviceNow + 60 * 60_000L
        val futureEnd = futureStart + 90 * 60_000L

        val activeByStatus = validLiveSession("s1", futureStart, futureEnd, status = SessionStatus.ACTIVE_LISTENING)
        val activeByUser = validLiveSession("s2", futureStart, futureEnd, userStatus = UserAttendanceStatus.ACTIVE_LISTENING)
        val joiningByStatus = validLiveSession("s3", futureStart, futureEnd, status = SessionStatus.JOINING)
        val joiningByUser = validLiveSession("s4", futureStart, futureEnd, userStatus = UserAttendanceStatus.JOINING)
        val disabled = validLiveSession("s5", futureStart, futureEnd, autoJoinEnabled = false)
        val valid = validLiveSession("s6", futureStart, futureEnd)

        assertEquals("active_listening", ClassScheduler.evaluateScheduleSkipReason(activeByStatus, deviceNow))
        assertEquals("active_listening", ClassScheduler.evaluateScheduleSkipReason(activeByUser, deviceNow))
        assertEquals("joining", ClassScheduler.evaluateScheduleSkipReason(joiningByStatus, deviceNow))
        assertEquals("joining", ClassScheduler.evaluateScheduleSkipReason(joiningByUser, deviceNow))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(activeByStatus, deviceNow))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(activeByUser, deviceNow))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(joiningByStatus, deviceNow))
        assertNull(ClassScheduler.computeAlarmTriggerMillis(joiningByUser, deviceNow))

        val summary = ClassScheduler.scheduleAllUpcoming(
            context = app,
            sessions = listOf(activeByStatus, activeByUser, joiningByStatus, joiningByUser, disabled, valid),
            autoJoinEnabled = true,
            enqueueBackupWorker = false,
            deviceNowMillis = deviceNow
        )
        assertEquals(1, summary.scheduledCount)
        assertEquals(2, summary.skipReasons["active_listening"])
        assertEquals(2, summary.skipReasons["joining"])
        assertEquals(1, summary.skipReasons["auto_join_disabled"])

        val disabledSummary = ClassScheduler.scheduleAllUpcoming(
            context = app,
            sessions = listOf(valid, disabled),
            autoJoinEnabled = false,
            enqueueBackupWorker = false,
            deviceNowMillis = deviceNow
        )
        assertEquals(0, disabledSummary.scheduledCount)
        assertEquals(2, disabledSummary.skipReasons["global_auto_join_disabled"])
    }

    @Test
    fun `ClassScheduler converts server clock trigger to device clock ONCE`() {
        val app = ApplicationProvider.getApplicationContext<LmsAssistantApp>()
        val deviceNow = 1_760_000_000_000L
        val serverOffset = 2 * 3_600_000L // server is +2h ahead of device
        val serverNow = deviceNow + serverOffset
        val serverClock = ServerClock { deviceNow }.apply {
            restoreOffset(serverOffset, markSynced = true)
        }

        // Session starts 30 min after serverNow => ideal server trigger is 27 min after serverNow
        val classStartServer = serverNow + 30 * 60_000L
        val classEndServer = classStartServer + 90 * 60_000L
        val session = validLiveSession("offset_test", classStartServer, classEndServer, serverStatus = NodeRoomSessionState.UPCOMING)

        assertEquals(
            deviceNow + 27 * 60_000L,
            ClassScheduler.convertServerTriggerToDeviceMillis(
                serverTriggerMillis = classStartServer - ClassScheduler.PRE_JOIN_LEAD_MILLIS,
                serverOffsetMillis = serverOffset,
                deviceNowMillis = deviceNow
            )
        )
        // Floor check at deviceNow + 5s
        assertEquals(
            deviceNow + 5_000L,
            ClassScheduler.convertServerTriggerToDeviceMillis(
                serverTriggerMillis = serverNow - 60_000L,
                serverOffsetMillis = serverOffset,
                deviceNowMillis = deviceNow
            )
        )

        val summary = ClassScheduler.scheduleAllUpcoming(
            context = app,
            sessions = listOf(session),
            autoJoinEnabled = true,
            enqueueBackupWorker = false,
            serverClock = serverClock,
            deviceNowMillis = deviceNow
        )
        assertEquals(1, summary.scheduledCount)
        val entry = ClassScheduler.snapshotFlow.value.entries["offset_test"]
        assertNotNull(entry)
        assertEquals(deviceNow + 27 * 60_000L, entry!!.triggerAtMillis)
        ClassScheduler.cancelAllAlarms(app)
    }

    @Test
    fun `evaluateAlarmFireGuard skips running service, ended class, and early alarm over 30m`() {
        val now = 1_760_000_000_000L

        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = ClassScheduler.WAKE_TEST_CLASS_ID,
                startTimeMillis = now + 10 * 3_600_000L,
                endTimeMillis = 0L,
                isServiceRunning = true,
                serverNowMillis = now
            ) is ClassScheduler.AlarmFireGuardResult.Proceed
        )

        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c1",
                startTimeMillis = now,
                endTimeMillis = now + 3_600_000L,
                isServiceRunning = true,
                serverNowMillis = now
            ) is ClassScheduler.AlarmFireGuardResult.Skip
        )

        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c2",
                startTimeMillis = now - 2 * 3_600_000L,
                endTimeMillis = now - 1_000L,
                isServiceRunning = false,
                serverNowMillis = now
            ) is ClassScheduler.AlarmFireGuardResult.Skip
        )

        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c3",
                startTimeMillis = now + 31 * 60_000L,
                endTimeMillis = now + 120 * 60_000L,
                isServiceRunning = false,
                serverNowMillis = now
            ) is ClassScheduler.AlarmFireGuardResult.Skip
        )

        assertTrue(
            ClassScheduler.evaluateAlarmFireGuard(
                classId = "c4",
                startTimeMillis = now + 3 * 60_000L,
                endTimeMillis = now + 90 * 60_000L,
                isServiceRunning = false,
                serverNowMillis = now
            ) is ClassScheduler.AlarmFireGuardResult.Proceed
        )
    }

    @Test
    fun `EXTRA_TRIGGERED_BY_AUTO_JOIN forwards accurately and manual clicks stay false`() {
        val app = ApplicationProvider.getApplicationContext<LmsAssistantApp>()

        val defaultIntent = ClassAssistantService.buildSessionOpenIntent(
            context = app,
            classId = "c1",
            classTitle = "ریاضی",
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/aaaa1111bbbb2222cccc3333dddd4444/99",
            startTimeMillis = 1000L,
            endTimeMillis = 5000L,
            isManualMode = true
        )
        assertFalse(defaultIntent.getBooleanExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, true))

        val autoIntent = ClassAssistantService.buildSessionOpenIntent(
            context = app,
            classId = "c1",
            classTitle = "ریاضی",
            joinUrl = "https://lms3.ui.ac.ir/jaam/joinfast/aaaa1111bbbb2222cccc3333dddd4444/99",
            startTimeMillis = 1000L,
            endTimeMillis = 5000L,
            isManualMode = false,
            triggeredByAutoJoin = true
        )
        assertTrue(autoIntent.getBooleanExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, false))

        val vmSource = resolveProjectFile("app/src/main/java/com/example/ui/MainViewModel.kt").readText()
        val launchStart = vmSource.indexOf("fun launchLiveSessionNow(")
        val launchEnd = vmSource.indexOf("fun ", launchStart + 10).takeIf { it > launchStart } ?: vmSource.length
        val launchBody = vmSource.substring(launchStart, launchEnd)
        assertTrue(launchBody.contains("putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, false)"))

        val schedSource = resolveProjectFile("app/src/main/java/com/example/scheduler/ClassScheduler.kt").readText()
        assertTrue(schedSource.contains("putExtra(EXTRA_TRIGGERED_BY_AUTO_JOIN, true)"))
        assertTrue(schedSource.contains("ClassScheduler.evaluateAlarmFireGuard("))
        assertTrue(schedSource.contains("getBooleanExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, true)"))
        assertTrue(schedSource.contains("inputData.getBoolean(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, true)"))

        val svcSource = resolveProjectFile("app/src/main/java/com/example/service/ClassAssistantService.kt").readText()
        assertTrue(svcSource.contains("intent.getBooleanExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, false)"))

        val appSource = resolveProjectFile("app/src/main/java/com/example/LmsAssistantApp.kt").readText()
        assertTrue(appSource.contains("putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, true)"))
    }

    @Test
    fun `rescheduleFromStorage with resetServerClock clears in-memory and persisted clock offset`() = runTest {
        val app = ApplicationProvider.getApplicationContext<LmsAssistantApp>()
        val container = app.container
        container.lmsClient.serverClock.restoreOffset(3 * 3_600_000L, markSynced = true)
        container.settingsStore.saveServerClockOffsetMillis(3 * 3_600_000L)
        assertTrue(container.lmsClient.serverClock.isSynced())
        assertEquals(3 * 3_600_000L to true, container.settingsStore.loadServerClockOffset())

        val latch = CountDownLatch(1)
        app.rescheduleFromStorage(resetServerClock = true) {
            latch.countDown()
        }
        assertTrue("rescheduleFromStorage did not finish in time", latch.await(5, TimeUnit.SECONDS))

        assertFalse(container.lmsClient.serverClock.isSynced())
        assertEquals(0L, container.lmsClient.serverClock.currentOffsetMillis())
        assertEquals(0L to false, container.settingsStore.loadServerClockOffset())

        // Verify BootCompletedReceiver handles TIME_CHANGED / TIMEZONE_CHANGED cleanly
        val receiverSource = resolveProjectFile("app/src/main/java/com/example/scheduler/ClassScheduler.kt").readText()
        val bootStart = receiverSource.indexOf("class BootCompletedReceiver")
        val bootEnd = receiverSource.indexOf("class ScheduleSyncWorker")
        val bootBody = receiverSource.substring(bootStart, bootEnd)
        assertTrue(bootBody.contains("Intent.ACTION_TIME_CHANGED"))
        assertTrue(bootBody.contains("Intent.ACTION_TIMEZONE_CHANGED"))
        assertTrue(bootBody.contains("resetToDeviceClock()"))
        assertTrue(bootBody.contains("rescheduleFromStorage(resetServerClock = clockChanged)"))
    }

    @Test
    fun `ScheduleScreen displays ready-to-join badge and effective auto-join checkbox copy`() {
        val uiSource = resolveProjectFile("app/src/main/java/com/example/ui/ScheduleScreen.kt").readText()
        assertTrue(uiSource.contains("isLiveNow -> Quad("))
        assertTrue(uiSource.contains("\"آماده ورود\""))
        assertTrue(uiSource.contains("checked = autoJoinEnabled && session.autoJoinEnabled"))
        assertTrue(uiSource.contains("ورود خودکار (در تنظیمات خاموش است — فقط دستی)"))
        assertTrue(uiSource.contains("ورود خودکار برای این کلاس خاموش است"))
        assertTrue(uiSource.contains("ورود خودکار فعال • آماده ورود"))
        assertTrue(uiSource.contains("ورود خودکار فعال"))
    }
}
