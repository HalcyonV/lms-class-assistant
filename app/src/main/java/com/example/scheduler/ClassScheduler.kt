package com.example.scheduler

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.LmsAssistantApp
import com.example.domain.ClassSession
import com.example.domain.LogCategory
import com.example.domain.OngoingSessionPolicy
import com.example.domain.ScheduledAlarmEntry
import com.example.domain.SchedulerSnapshot
import com.example.domain.ServerClock
import com.example.domain.SessionStatus
import com.example.domain.UserAttendanceStatus
import com.example.service.ClassAssistantService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ScheduleSummary(
    val scheduledCount: Int,
    val exactCount: Int,
    val inexactCount: Int,
    val exactPermissionMissing: Boolean,
    val skipReasons: Map<String, Int> = emptyMap()
)

enum class WakeTestStatus {
    IDLE,
    SCHEDULED,
    FIRED,
    SUCCEEDED,
    FAILED,
    CANCELLED
}

data class WakeTestSnapshot(
    val status: WakeTestStatus = WakeTestStatus.IDLE,
    val triggerAtMillis: Long = 0L,
    val isExact: Boolean = false,
    val detailFa: String = "",
    val updatedAtMillis: Long = 0L,
    val runId: String = ""
)

object ClassScheduler {
    const val EXTRA_CLASS_ID = "extra_class_id"
    const val EXTRA_CLASS_TITLE = "extra_class_title"
    const val EXTRA_JOIN_URL = "extra_join_url"
    const val EXTRA_START_TIME = "extra_start_time"
    const val EXTRA_END_TIME = "extra_end_time"
    const val EXTRA_MANUAL_MODE = "extra_manual_mode"
    const val EXTRA_LATE_JOIN = "extra_late_join"
    const val EXTRA_SOURCE_DATE_LABEL = "extra_source_date_label"
    const val EXTRA_USER_DISPLAY_NAME = "extra_user_display_name"
    const val EXTRA_TRIGGERED_BY_AUTO_JOIN = "extra_triggered_by_auto_join"
    const val EXTRA_WAKE_TEST_RUN_ID = "extra_wake_test_run_id"
    const val PRE_JOIN_LEAD_MINUTES = 3
    const val PRE_JOIN_LEAD_MILLIS = PRE_JOIN_LEAD_MINUTES * 60_000L
    const val LATE_JOIN_GRACE_MILLIS = 10 * 60_000L
    const val WAKE_TEST_CLASS_ID = "wake_up_test_room"
    const val WAKE_TEST_TITLE = "تست بیدار شدن (جلسه تست LMS)"
    const val WAKE_TEST_DELAY_MILLIS = 2 * 60_000L
    const val WAKE_TEST_TIMEOUT_MILLIS = 65_000L
    const val WAKE_TEST_MAX_ATTEMPTS = 6
    private const val PREFS_ALARM_IDS = "lms_scheduled_ids"
    private const val KEY_IDS = "ids"
    private const val KEY_ENTRIES = "alarm_entries_v2"
    private const val PREFS_WAKE_TEST = "lms_wake_test_state"
    private const val KEY_WT_STATUS = "status"
    private const val KEY_WT_TRIGGER_AT = "trigger_at"
    private const val KEY_WT_EXACT = "is_exact"
    private const val KEY_WT_DETAIL = "detail_fa"
    private const val KEY_WT_UPDATED_AT = "updated_at"
    private const val KEY_WT_RUN_ID = "run_id"
    private const val PERIODIC_WORK_NAME = "ui_lms_periodic_sync"
    private val wakeTestLock = Any()

    fun isTerminalWakeTestStatus(status: WakeTestStatus): Boolean =
        status == WakeTestStatus.SUCCEEDED ||
            status == WakeTestStatus.FAILED ||
            status == WakeTestStatus.CANCELLED

    /**
     * Computes when an alarm should fire for [session], or returns null when NO alarm should be scheduled.
     * Strictly prevents already-started / past classes (beyond [lateGraceMillis]) from firing immediately
     * when the calendar is synced, after reboot, or after app updates.
     */
    fun evaluateScheduleSkipReason(
        session: ClassSession,
        nowMillis: Long,
        lateGraceMillis: Long = LATE_JOIN_GRACE_MILLIS
    ): String? = when {
        session.isDryRun -> "dry_run"
        !session.autoJoinEnabled -> "auto_join_disabled"
        session.endedByInstructor -> "ended_by_instructor"
        session.status == SessionStatus.COMPLETED || session.status == SessionStatus.CANCELLED -> "completed_or_cancelled"
        session.status == SessionStatus.ACTIVE_LISTENING || session.userStatus == UserAttendanceStatus.ACTIVE_LISTENING -> "active_listening"
        session.status == SessionStatus.JOINING || session.userStatus == UserAttendanceStatus.JOINING -> "joining"
        session.userStatus == UserAttendanceStatus.LEFT_BY_USER -> "left_by_user"
        session.endTimeMillis > 0L && session.endTimeMillis <= nowMillis -> "ended_by_time"
        session.startTimeMillis <= 0L -> "missing_start_time"
        session.startTimeMillis + lateGraceMillis <= nowMillis -> "past_grace_window"
        else -> null
    }

    /**
     * Converts a server-time alarm timestamp to device-clock epoch ONCE using [serverOffsetMillis]
     * (`deviceTrigger = serverTrigger - serverOffsetMillis`), floored at `deviceNowMillis + 5s`.
     */
    fun convertServerTriggerToDeviceMillis(
        serverTriggerMillis: Long,
        serverOffsetMillis: Long,
        deviceNowMillis: Long
    ): Long = (serverTriggerMillis - serverOffsetMillis).coerceAtLeast(deviceNowMillis + 5_000L)

    sealed class AlarmFireGuardResult {
        data object Proceed : AlarmFireGuardResult()
        data class Skip(val reasonFa: String) : AlarmFireGuardResult()
    }

    fun evaluateAlarmFireGuard(
        classId: String,
        startTimeMillis: Long,
        endTimeMillis: Long,
        isServiceRunning: Boolean,
        serverNowMillis: Long,
        earlyWindowMillis: Long = OngoingSessionPolicy.AUTO_JOIN_EARLY_WINDOW_MILLIS,
        globalAutoJoinEnabled: Boolean = true,
        sessionAutoJoinEnabled: Boolean = true,
        userStatus: UserAttendanceStatus = UserAttendanceStatus.IDLE
    ): AlarmFireGuardResult {
        if (classId == WAKE_TEST_CLASS_ID) return AlarmFireGuardResult.Proceed
        if (!globalAutoJoinEnabled) {
            return AlarmFireGuardResult.Skip("ورود خودکار در تنظیمات خاموش است؛ آلارم نادیده گرفته شد.")
        }
        if (!sessionAutoJoinEnabled) {
            return AlarmFireGuardResult.Skip("ورود خودکار برای این کلاس خاموش است؛ آلارم نادیده گرفته شد.")
        }
        if (userStatus == UserAttendanceStatus.LEFT_BY_USER) {
            return AlarmFireGuardResult.Skip("کاربر قبلاً از این کلاس خارج شده است؛ آلارم دوباره فعال نشد.")
        }
        if (isServiceRunning) {
            return AlarmFireGuardResult.Skip("جلسه دیگری در حال اجرا است؛ آلارم تکراری نادیده گرفته شد.")
        }
        val effectiveEnd = when {
            endTimeMillis > 0L -> endTimeMillis
            startTimeMillis > 0L -> startTimeMillis + OngoingSessionPolicy.DEFAULT_UNKNOWN_DURATION_MILLIS
            else -> 0L
        }
        if (effectiveEnd > 0L && serverNowMillis >= effectiveEnd) {
            return AlarmFireGuardResult.Skip("زمان کلاس به پایان رسیده است؛ آلارم قدیمی نادیده گرفته شد.")
        }
        if (startTimeMillis > 0L && startTimeMillis - serverNowMillis > earlyWindowMillis) {
            return AlarmFireGuardResult.Skip("آلارم بیش از ۳۰ دقیقه زودتر از شروع کلاس دریافت شد و نادیده گرفته شد.")
        }
        return AlarmFireGuardResult.Proceed
    }

    fun computeAlarmTriggerMillis(
        session: ClassSession,
        nowMillis: Long,
        preJoinLeadMillis: Long = PRE_JOIN_LEAD_MILLIS,
        lateGraceMillis: Long = LATE_JOIN_GRACE_MILLIS
    ): Long? {
        if (evaluateScheduleSkipReason(session, nowMillis, lateGraceMillis) != null) return null

        val idealTrigger = session.startTimeMillis - preJoinLeadMillis
        return if (idealTrigger > nowMillis) idealTrigger else nowMillis + 5_000L
    }

    /**
     * Produces a deterministic non-negative 31-bit requestCode from [classId] to minimize collisions.
     */
    fun stableRequestCode(classId: String): Int {
        val digest = MessageDigest.getInstance("SHA-256").digest(classId.toByteArray(Charsets.UTF_8))
        val raw = ((digest[0].toInt() and 0x7F) shl 24) or
            ((digest[1].toInt() and 0xFF) shl 16) or
            ((digest[2].toInt() and 0xFF) shl 8) or
            (digest[3].toInt() and 0xFF)
        return raw
    }

    internal fun buildAlarmDataUri(classId: String): Uri = "uilms://alarm/$classId".toUri()

    private val _snapshotFlow = MutableStateFlow(SchedulerSnapshot())
    val snapshotFlow: StateFlow<SchedulerSnapshot> = _snapshotFlow.asStateFlow()

    private val _wakeTestFlow = MutableStateFlow(WakeTestSnapshot())
    val wakeTestFlow: StateFlow<WakeTestSnapshot> = _wakeTestFlow.asStateFlow()

    fun canScheduleExactAlarms(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            am.canScheduleExactAlarms()
        } else {
            true
        }
    }

    fun isNotificationPermissionGranted(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
    }

    fun isBatteryUnrestricted(context: Context): Boolean {
        val pm = context.getSystemService(PowerManager::class.java)
        return pm?.isIgnoringBatteryOptimizations(context.packageName) ?: false
    }

    fun canUseFullScreenIntent(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.canUseFullScreenIntent()
        } else {
            true
        }
    }

    /**
     * Nullable permission probes for honest readiness checklists:
     * returns null (shown as amber/unknown, NEVER green) if the OS service is unavailable or throws.
     */
    fun checkExactAlarmGrantedNullable(context: Context): Boolean? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return null
                am.canScheduleExactAlarms()
            }.getOrNull()
        } else {
            true
        }
    }

    fun checkNotificationsGrantedNullable(context: Context): Boolean? {
        return runCatching {
            val systemEnabled = androidx.core.app.NotificationManagerCompat.from(context).areNotificationsEnabled()
            if (!systemEnabled) return@runCatching false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }.getOrNull()
    }

    fun checkBatteryUnrestrictedNullable(context: Context): Boolean? {
        return runCatching {
            val pm = context.getSystemService(PowerManager::class.java) ?: return null
            pm.isIgnoringBatteryOptimizations(context.packageName)
        }.getOrNull()
    }

    fun checkFullScreenIntentGrantedNullable(context: Context): Boolean? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return null
                nm.canUseFullScreenIntent()
            }.getOrNull()
        } else {
            true
        }
    }

    /**
     * Schedules an alarm using [AlarmManager.setAlarmClock] when exact alarms are permitted
     * so modern Android (12–16+) reliably wakes the device out of Doze and allows lock-screen
     * class launch. Falls back cleanly to setExactAndAllowWhileIdle -> setAndAllowWhileIdle.
     * Shared by both real scheduled classes and the 2-minute wake-up test.
     */
    private fun scheduleExactOrAlarmClock(
        context: Context,
        am: AlarmManager,
        triggerAt: Long,
        operation: PendingIntent,
        useExact: Boolean
    ): Boolean {
        if (!useExact) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
            return false
        }
        return try {
            val showIntent = Intent(context, com.example.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val showPi = PendingIntent.getActivity(
                context,
                0x4109,
                showIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.setAlarmClock(AlarmManager.AlarmClockInfo(triggerAt, showPi), operation)
            true
        } catch (_: SecurityException) {
            try {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                true
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, operation)
                false
            }
        }
    }

    fun refreshSnapshot(context: Context, autoJoinEnabled: Boolean) {
        val savedEntries = loadPersistedEntries(context)
        _snapshotFlow.value = SchedulerSnapshot(
            entries = savedEntries,
            exactAlarmGranted = canScheduleExactAlarms(context),
            notificationsGranted = isNotificationPermissionGranted(context),
            batteryUnrestricted = isBatteryUnrestricted(context),
            fullScreenIntentGranted = canUseFullScreenIntent(context),
            autoJoinEnabled = autoJoinEnabled,
            lastUpdatedMillis = System.currentTimeMillis()
        )
    }

    fun scheduleAllUpcoming(
        context: Context,
        sessions: List<ClassSession>,
        autoJoinEnabled: Boolean,
        enqueueBackupWorker: Boolean = true,
        serverClock: ServerClock? = null,
        deviceNowMillis: Long = System.currentTimeMillis()
    ): ScheduleSummary {
        cancelAllAlarms(context)
        val useExact = canScheduleExactAlarms(context)
        if (!autoJoinEnabled) {
            refreshSnapshot(context, autoJoinEnabled = false)
            return ScheduleSummary(
                scheduledCount = 0,
                exactCount = 0,
                inexactCount = 0,
                exactPermissionMissing = !useExact,
                skipReasons = if (sessions.isEmpty()) emptyMap() else mapOf("global_auto_join_disabled" to sessions.size)
            )
        }

        // Convert server clock to device clock ONCE for AlarmManager triggers
        val serverOffsetMillis = serverClock?.currentOffsetMillis() ?: 0L
        val serverNowMillis = deviceNowMillis + serverOffsetMillis
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val savedIds = mutableSetOf<String>()
        val encodedEntries = mutableSetOf<String>()
        val entryMap = LinkedHashMap<String, ScheduledAlarmEntry>()
        val skipReasons = LinkedHashMap<String, Int>()
        var exactCount = 0
        var inexactCount = 0

        for (session in sessions) {
            val skipReason = evaluateScheduleSkipReason(session, serverNowMillis)
            if (skipReason != null) {
                skipReasons[skipReason] = (skipReasons[skipReason] ?: 0) + 1
                continue
            }
            val serverTriggerAt = computeAlarmTriggerMillis(session, serverNowMillis) ?: continue
            val deviceTriggerAt = convertServerTriggerToDeviceMillis(
                serverTriggerMillis = serverTriggerAt,
                serverOffsetMillis = serverOffsetMillis,
                deviceNowMillis = deviceNowMillis
            )
            val isLate = OngoingSessionPolicy.isLateJoin(session.startTimeMillis, serverTriggerAt)
            val intent = Intent(context, ClassAlarmReceiver::class.java).apply {
                data = buildAlarmDataUri(session.id)
                putExtra(EXTRA_CLASS_ID, session.id)
                putExtra(EXTRA_CLASS_TITLE, session.title)
                putExtra(EXTRA_JOIN_URL, session.joinUrl)
                putExtra(EXTRA_START_TIME, session.startTimeMillis)
                putExtra(EXTRA_END_TIME, session.endTimeMillis)
                putExtra(EXTRA_LATE_JOIN, isLate)
                putExtra(EXTRA_SOURCE_DATE_LABEL, session.sourceDateLabel)
                putExtra(EXTRA_TRIGGERED_BY_AUTO_JOIN, true)
            }
            val requestCode = stableRequestCode(session.id)
            val pi = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val scheduledExact = scheduleExactOrAlarmClock(
                context = context,
                am = am,
                triggerAt = deviceTriggerAt,
                operation = pi,
                useExact = useExact
            )
            if (scheduledExact) exactCount++ else inexactCount++
            savedIds.add(session.id)
            encodedEntries.add("${session.id}|$deviceTriggerAt|$scheduledExact")
            entryMap[session.id] = ScheduledAlarmEntry(
                classId = session.id,
                triggerAtMillis = deviceTriggerAt,
                isExact = scheduledExact
            )
        }

        context.getSharedPreferences(PREFS_ALARM_IDS, Context.MODE_PRIVATE).edit {
            putStringSet(KEY_IDS, savedIds)
            putStringSet(KEY_ENTRIES, encodedEntries)
        }

        _snapshotFlow.value = SchedulerSnapshot(
            entries = entryMap,
            exactAlarmGranted = useExact,
            notificationsGranted = isNotificationPermissionGranted(context),
            batteryUnrestricted = isBatteryUnrestricted(context),
            fullScreenIntentGranted = canUseFullScreenIntent(context),
            autoJoinEnabled = true,
            lastUpdatedMillis = deviceNowMillis
        )

        if (enqueueBackupWorker) {
            schedulePeriodicBackupWorker(context)
        }
        return ScheduleSummary(
            scheduledCount = exactCount + inexactCount,
            exactCount = exactCount,
            inexactCount = inexactCount,
            exactPermissionMissing = !useExact,
            skipReasons = skipReasons
        )
    }

    private fun loadPersistedEntries(context: Context): Map<String, ScheduledAlarmEntry> {
        val rawSet = context.getSharedPreferences(PREFS_ALARM_IDS, Context.MODE_PRIVATE)
            .getStringSet(KEY_ENTRIES, emptySet()).orEmpty()
        val now = System.currentTimeMillis()
        val map = LinkedHashMap<String, ScheduledAlarmEntry>()
        for (item in rawSet) {
            val parts = item.split('|')
            if (parts.size != 3) continue
            val id = parts[0]
            val trigger = parts[1].toLongOrNull() ?: continue
            val isExact = parts[2].toBooleanStrictOrNull() ?: false
            if (trigger + LATE_JOIN_GRACE_MILLIS < now) continue
            map[id] = ScheduledAlarmEntry(id, trigger, isExact)
        }
        return map
    }

    fun cancelAllAlarms(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_ALARM_IDS, Context.MODE_PRIVATE)
        val existingIds = prefs.getStringSet(KEY_IDS, emptySet()).orEmpty()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (id in existingIds) {
            val intent = Intent(context, ClassAlarmReceiver::class.java).apply {
                data = buildAlarmDataUri(id)
            }
            val pi = PendingIntent.getBroadcast(
                context,
                stableRequestCode(id),
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }
        prefs.edit {
            remove(KEY_IDS)
            remove(KEY_ENTRIES)
        }
        _snapshotFlow.value = _snapshotFlow.value.copy(
            entries = emptyMap(),
            lastUpdatedMillis = System.currentTimeMillis()
        )
    }

    fun schedulePeriodicBackupWorker(context: Context) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()
        val request = PeriodicWorkRequestBuilder<ScheduleSyncWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(
            PERIODIC_WORK_NAME,
            ExistingPeriodicWorkPolicy.KEEP,
            request
        )
    }

    fun cancelAllWork(context: Context) {
        cancelAllAlarms(context)
        cancelWakeUpTest(context)
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
    }

    /**
     * Schedules a one-shot wake-up test alarm [delayMillis] from now using the EXACT SAME
     * AlarmManager -> ClassAlarmReceiver -> ClassAssistantService -> SessionActivity pipeline
     * used for real scheduled classes. Does not modify real class alarms.
     */
    fun scheduleWakeUpTest(
        context: Context,
        delayMillis: Long = WAKE_TEST_DELAY_MILLIS,
        nowMillis: Long = System.currentTimeMillis()
    ): WakeTestSnapshot {
        cancelWakeUpTestAlarmOnly(context)
        val triggerAt = nowMillis + delayMillis.coerceAtLeast(1_000L)
        val useExact = canScheduleExactAlarms(context)
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        val runId = java.util.UUID.randomUUID().toString()
        val intent = Intent(context, ClassAlarmReceiver::class.java).apply {
            data = buildAlarmDataUri(WAKE_TEST_CLASS_ID)
            putExtra(EXTRA_CLASS_ID, WAKE_TEST_CLASS_ID)
            putExtra(EXTRA_CLASS_TITLE, WAKE_TEST_TITLE)
            putExtra(EXTRA_JOIN_URL, com.example.domain.LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL)
            putExtra(EXTRA_START_TIME, triggerAt)
            putExtra(EXTRA_END_TIME, 0L)
            putExtra(EXTRA_MANUAL_MODE, false)
            putExtra(EXTRA_LATE_JOIN, false)
            putExtra(EXTRA_TRIGGERED_BY_AUTO_JOIN, true)
            putExtra(EXTRA_WAKE_TEST_RUN_ID, runId)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            stableRequestCode(WAKE_TEST_CLASS_ID),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val scheduledExact = scheduleExactOrAlarmClock(
            context = context,
            am = am,
            triggerAt = triggerAt,
            operation = pi,
            useExact = useExact
        )

        val fullScreenOk = canUseFullScreenIntent(context)
        val detail = when {
            scheduledExact && fullScreenOk -> "آلارم دقیق تست تنظیم شد؛ ۲ دقیقه دیگر صفحه قفل بیدار می‌شود و جلسه تست LMS خودکار باز می‌شود."
            scheduledExact -> "آلارم دقیق تنظیم شد، اما مجوز «نمایش تمام‌صفحه روی قفل» خاموش است؛ آن را فعال کنید تا بدون لمس نوتیف باز شود."
            else -> "مجوز آلارم دقیق فعال نیست؛ تست با آلارم تقریبی تنظیم شد."
        }
        return synchronized(wakeTestLock) {
            persistWakeTestSnapshot(
                context = context,
                snapshot = WakeTestSnapshot(
                    status = WakeTestStatus.SCHEDULED,
                    triggerAtMillis = triggerAt,
                    isExact = scheduledExact,
                    detailFa = detail,
                    updatedAtMillis = nowMillis,
                    runId = runId
                )
            )
        }
    }

    /**
     * Cancels a pending wake-up test alarm before it fires without touching real class alarms.
     */
    fun cancelWakeUpTest(context: Context): Boolean = synchronized(wakeTestLock) {
        val current = readWakeTestSnapshot(context)
        val hadScheduled = _wakeTestFlow.value.status == WakeTestStatus.SCHEDULED ||
            current.status == WakeTestStatus.SCHEDULED
        cancelWakeUpTestAlarmOnly(context)
        if (hadScheduled) {
            persistWakeTestSnapshot(
                context = context,
                snapshot = WakeTestSnapshot(
                    status = WakeTestStatus.CANCELLED,
                    triggerAtMillis = 0L,
                    isExact = false,
                    detailFa = "تست بیدار شدن قبل از اجرا لغو شد.",
                    updatedAtMillis = System.currentTimeMillis(),
                    runId = current.runId
                )
            )
        }
        hadScheduled
    }

    private fun cancelWakeUpTestAlarmOnly(context: Context) {
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, ClassAlarmReceiver::class.java).apply {
            data = buildAlarmDataUri(WAKE_TEST_CLASS_ID)
        }
        val pi = PendingIntent.getBroadcast(
            context,
            stableRequestCode(WAKE_TEST_CLASS_ID),
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            am.cancel(pi)
            pi.cancel()
        }
    }

    /**
     * Atomically records a wake-test outcome under [wakeTestLock], keyed by [runId].
     * - Rejects stale [runId] when current run has a different non-blank [runId].
     * - Never overwrites a terminal status (SUCCEEDED, FAILED, CANCELLED).
     * - Rejects duplicate FIRED events for the same [runId].
     * Returns true if the outcome was persisted, false if rejected.
     */
    fun tryRecordWakeTestOutcome(
        context: Context,
        runId: String,
        status: WakeTestStatus,
        detailFa: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Boolean = synchronized(wakeTestLock) {
        val current = readWakeTestSnapshot(context)
        if (runId.isNotBlank() && current.runId.isNotBlank() && current.runId != runId) {
            return@synchronized false
        }
        if (isTerminalWakeTestStatus(current.status)) {
            return@synchronized false
        }
        if (status == WakeTestStatus.FIRED && current.status == WakeTestStatus.FIRED) {
            return@synchronized false
        }
        val effectiveRunId = runId.ifBlank { current.runId }
        persistWakeTestSnapshot(
            context = context,
            snapshot = current.copy(
                status = status,
                detailFa = detailFa,
                updatedAtMillis = nowMillis,
                runId = effectiveRunId
            )
        )
        true
    }

    fun recordWakeTestOutcome(
        context: Context,
        status: WakeTestStatus,
        detailFa: String,
        runId: String = ""
    ): WakeTestSnapshot {
        tryRecordWakeTestOutcome(
            context = context,
            runId = runId,
            status = status,
            detailFa = detailFa
        )
        return readWakeTestSnapshot(context)
    }

    fun refreshWakeTestSnapshot(context: Context): WakeTestSnapshot = synchronized(wakeTestLock) {
        val loaded = readWakeTestSnapshot(context)
        _wakeTestFlow.value = loaded
        loaded
    }

    private fun readWakeTestSnapshot(context: Context): WakeTestSnapshot {
        val prefs = context.getSharedPreferences(PREFS_WAKE_TEST, Context.MODE_PRIVATE)
        val rawStatus = prefs.getString(KEY_WT_STATUS, null)
        val status = runCatching {
            if (rawStatus != null) WakeTestStatus.valueOf(rawStatus) else WakeTestStatus.IDLE
        }.getOrDefault(WakeTestStatus.IDLE)
        return WakeTestSnapshot(
            status = status,
            triggerAtMillis = prefs.getLong(KEY_WT_TRIGGER_AT, 0L),
            isExact = prefs.getBoolean(KEY_WT_EXACT, false),
            detailFa = prefs.getString(KEY_WT_DETAIL, "").orEmpty(),
            updatedAtMillis = prefs.getLong(KEY_WT_UPDATED_AT, 0L),
            runId = prefs.getString(KEY_WT_RUN_ID, "").orEmpty()
        )
    }

    private fun persistWakeTestSnapshot(context: Context, snapshot: WakeTestSnapshot): WakeTestSnapshot {
        context.getSharedPreferences(PREFS_WAKE_TEST, Context.MODE_PRIVATE).edit {
            putString(KEY_WT_STATUS, snapshot.status.name)
            putLong(KEY_WT_TRIGGER_AT, snapshot.triggerAtMillis)
            putBoolean(KEY_WT_EXACT, snapshot.isExact)
            putString(KEY_WT_DETAIL, snapshot.detailFa)
            putLong(KEY_WT_UPDATED_AT, snapshot.updatedAtMillis)
            putString(KEY_WT_RUN_ID, snapshot.runId)
        }
        _wakeTestFlow.value = snapshot
        return snapshot
    }
}

class ClassAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val classId = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID) ?: return
        val classTitle = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE) ?: "کلاس آنلاین LMS"
        val joinUrl = intent.getStringExtra(ClassScheduler.EXTRA_JOIN_URL) ?: return
        val startTime = intent.getLongExtra(ClassScheduler.EXTRA_START_TIME, 0L)
        val endTime = intent.getLongExtra(ClassScheduler.EXTRA_END_TIME, 0L)
        val isManualMode = intent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, false)
        val isLateJoin = intent.getBooleanExtra(ClassScheduler.EXTRA_LATE_JOIN, false)
        val sourceDateLabel = intent.getStringExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL).orEmpty()
        val userDisplayName = intent.getStringExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME).orEmpty()
        val triggeredByAutoJoin = intent.getBooleanExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, true)
        val wakeTestRunId = intent.getStringExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID).orEmpty()
        val isWakeTest = (classId == ClassScheduler.WAKE_TEST_CLASS_ID)

        val appForGuard = context.applicationContext as? LmsAssistantApp
        val serverNowMillis = appForGuard?.container?.lmsClient?.serverClock?.adjustedNowMillis()
            ?: System.currentTimeMillis()
        val guard = ClassScheduler.evaluateAlarmFireGuard(
            classId = classId,
            startTimeMillis = startTime,
            endTimeMillis = endTime,
            isServiceRunning = ClassAssistantService.activeState.value.isRunning,
            serverNowMillis = serverNowMillis
        )
        if (guard is ClassScheduler.AlarmFireGuardResult.Skip) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    appForGuard?.container?.repository?.log(
                        LogCategory.SCHEDULE,
                        guard.reasonFa,
                        classTitle = classTitle
                    )
                } finally {
                    pending.finish()
                }
            }
            return
        }

        // Hold a brief CPU wake lock during handoff so the sleeping device finishes starting the service
        val wakeLock = runCatching {
            val pm = context.getSystemService(PowerManager::class.java)
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "uilms:alarm_handoff")?.apply {
                setReferenceCounted(false)
                acquire(15_000L)
            }
        }.getOrNull()

        if (!isWakeTest && appForGuard != null) {
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val settings = appForGuard.container.settingsStore.getCurrent()
                    val persistedSession = appForGuard.container.repository.getSessionById(classId)
                    val refreshedNow = appForGuard.container.lmsClient.serverClock.adjustedNowMillis()
                    val freshGuard = ClassScheduler.evaluateAlarmFireGuard(
                        classId = classId,
                        startTimeMillis = persistedSession?.startTimeMillis?.takeIf { it > 0L } ?: startTime,
                        endTimeMillis = persistedSession?.endTimeMillis?.takeIf { it > 0L } ?: endTime,
                        isServiceRunning = ClassAssistantService.activeState.value.isRunning,
                        serverNowMillis = refreshedNow,
                        globalAutoJoinEnabled = settings.autoJoinEnabled,
                        sessionAutoJoinEnabled = persistedSession?.autoJoinEnabled ?: true,
                        userStatus = persistedSession?.userStatus ?: UserAttendanceStatus.IDLE
                    )
                    if (freshGuard is ClassScheduler.AlarmFireGuardResult.Skip) {
                        appForGuard.container.repository.log(
                            LogCategory.SCHEDULE,
                            freshGuard.reasonFa,
                            classTitle = classTitle
                        )
                        return@launch
                    }
                    val serviceIntent = Intent(context, ClassAssistantService::class.java).apply {
                        action = ClassAssistantService.ACTION_START_SESSION
                        putExtra(ClassScheduler.EXTRA_CLASS_ID, classId)
                        putExtra(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
                        putExtra(ClassScheduler.EXTRA_JOIN_URL, persistedSession?.joinUrl?.takeIf { it.isNotBlank() } ?: joinUrl)
                        putExtra(ClassScheduler.EXTRA_START_TIME, persistedSession?.startTimeMillis?.takeIf { it > 0L } ?: startTime)
                        putExtra(ClassScheduler.EXTRA_END_TIME, persistedSession?.endTimeMillis?.takeIf { it > 0L } ?: endTime)
                        putExtra(ClassScheduler.EXTRA_MANUAL_MODE, isManualMode)
                        putExtra(ClassScheduler.EXTRA_LATE_JOIN, isLateJoin)
                        putExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL, sourceDateLabel)
                        putExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME, userDisplayName)
                        putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, triggeredByAutoJoin)
                    }
                    ContextCompat.startForegroundService(context, serviceIntent)
                } catch (e: Exception) {
                    val errDetail = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}"
                    appForGuard.container.repository.updateSessionStatus(classId, SessionStatus.ERROR)
                    appForGuard.container.repository.log(
                        LogCategory.ERROR,
                        "شروع سرویس پیش‌زمینه در زمان آلارم ناموفق بود ($errDetail). اعلان فوری و کار جایگزین فعال شد.",
                        classTitle = classTitle
                    )
                    ClassAssistantService.postHighPrioritySessionAlert(
                        context = context,
                        classId = classId,
                        classTitle = classTitle,
                        joinUrl = joinUrl,
                        startTimeMillis = startTime,
                        endTimeMillis = endTime,
                        isManualMode = isManualMode,
                        messageText = "زمان کلاس فرا رسیده ولی شروع خودکار مسدود شد — برای ورود لمس کنید.",
                        isLateJoin = isLateJoin,
                        sourceDateLabel = sourceDateLabel,
                        userDisplayName = userDisplayName,
                        triggeredByAutoJoin = triggeredByAutoJoin
                    )
                    enqueueAlarmFallbackWork(
                        context = context,
                        classId = classId,
                        classTitle = classTitle,
                        joinUrl = joinUrl,
                        startTime = startTime,
                        endTime = endTime,
                        reason = errDetail,
                        isLateJoin = isLateJoin,
                        sourceDateLabel = sourceDateLabel,
                        userDisplayName = userDisplayName,
                        triggeredByAutoJoin = triggeredByAutoJoin
                    )
                } finally {
                    wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
                    pending.finish()
                }
            }
            return
        }

        if (isWakeTest) {
            val accepted = ClassScheduler.tryRecordWakeTestOutcome(
                context = context,
                runId = wakeTestRunId,
                status = WakeTestStatus.FIRED,
                detailFa = "آلارم تست بیدار شدن اجرا شد؛ در حال باز کردن جلسه تست LMS..."
            )
            if (!accepted) {
                wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
                return
            }
        }

        val serviceIntent = Intent(context, ClassAssistantService::class.java).apply {
            action = ClassAssistantService.ACTION_START_SESSION
            putExtra(ClassScheduler.EXTRA_CLASS_ID, classId)
            putExtra(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
            putExtra(ClassScheduler.EXTRA_JOIN_URL, joinUrl)
            putExtra(ClassScheduler.EXTRA_START_TIME, startTime)
            putExtra(ClassScheduler.EXTRA_END_TIME, endTime)
            putExtra(ClassScheduler.EXTRA_MANUAL_MODE, isManualMode)
            putExtra(ClassScheduler.EXTRA_LATE_JOIN, isLateJoin && !isWakeTest)
            putExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL, sourceDateLabel)
            putExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME, userDisplayName)
            putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, triggeredByAutoJoin)
            if (wakeTestRunId.isNotBlank()) {
                putExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID, wakeTestRunId)
            }
        }
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
            if (isWakeTest) {
                val pending = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        val app = context.applicationContext as? LmsAssistantApp
                        app?.container?.repository?.log(
                            LogCategory.SCHEDULE,
                            "آلارم تست بیدار شدن دریافت شد و سرویس پیش‌زمینه با همان مسیر آلارم کلاس‌ها آغاز شد.",
                            classTitle = classTitle
                        )
                    } finally {
                        wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
                        pending.finish()
                    }
                }
            } else {
                wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
            }
        } catch (e: Exception) {
            val errDetail = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}"
            if (isWakeTest) {
                ClassScheduler.tryRecordWakeTestOutcome(
                    context = context,
                    runId = wakeTestRunId,
                    status = WakeTestStatus.FAILED,
                    detailFa = "شروع سرویس پیش‌زمینه در زمان آلارم تست مسدود شد ($errDetail)."
                )
            }
            val pending = goAsync()
            CoroutineScope(Dispatchers.IO).launch {
                try {
                    val app = context.applicationContext as? LmsAssistantApp
                    if (!isWakeTest) {
                        app?.container?.repository?.updateSessionStatus(classId, SessionStatus.ERROR)
                    }
                    app?.container?.repository?.log(
                        LogCategory.ERROR,
                        if (isWakeTest) {
                            "تست بیدار شدن: شروع سرویس پیش‌زمینه ناموفق بود ($errDetail). اعلان فوری و کار جایگزین فعال شد."
                        } else {
                            "شروع سرویس پیش‌زمینه در زمان آلارم ناموفق بود ($errDetail). اعلان فوری و کار جایگزین فعال شد."
                        },
                        classTitle = classTitle
                    )
                    ClassAssistantService.postHighPrioritySessionAlert(
                        context = context,
                        classId = classId,
                        classTitle = classTitle,
                        joinUrl = joinUrl,
                        startTimeMillis = startTime,
                        endTimeMillis = endTime,
                        isManualMode = isManualMode,
                        messageText = "زمان کلاس فرا رسیده ولی شروع خودکار مسدود شد — برای ورود لمس کنید.",
                        isLateJoin = isLateJoin && !isWakeTest,
                        sourceDateLabel = sourceDateLabel,
                        userDisplayName = userDisplayName,
                        triggeredByAutoJoin = triggeredByAutoJoin
                    )
                    enqueueAlarmFallbackWork(
                        context = context,
                        classId = classId,
                        classTitle = classTitle,
                        joinUrl = joinUrl,
                        startTime = startTime,
                        endTime = endTime,
                        reason = errDetail,
                        isLateJoin = isLateJoin && !isWakeTest,
                        sourceDateLabel = sourceDateLabel,
                        userDisplayName = userDisplayName,
                        triggeredByAutoJoin = triggeredByAutoJoin,
                        wakeTestRunId = wakeTestRunId
                    )
                } finally {
                    wakeLock?.let { if (it.isHeld) runCatching { it.release() } }
                    pending.finish()
                }
            }
        }
    }

    private fun enqueueAlarmFallbackWork(
        context: Context,
        classId: String,
        classTitle: String,
        joinUrl: String,
        startTime: Long,
        endTime: Long,
        reason: String,
        isLateJoin: Boolean = false,
        sourceDateLabel: String = "",
        userDisplayName: String = "",
        triggeredByAutoJoin: Boolean = true,
        wakeTestRunId: String = ""
    ) {
        runCatching {
            val input = Data.Builder()
                .putString(ClassScheduler.EXTRA_CLASS_ID, classId)
                .putString(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
                .putString(ClassScheduler.EXTRA_JOIN_URL, joinUrl)
                .putLong(ClassScheduler.EXTRA_START_TIME, startTime)
                .putLong(ClassScheduler.EXTRA_END_TIME, endTime)
                .putBoolean(ClassScheduler.EXTRA_LATE_JOIN, isLateJoin)
                .putString(ClassScheduler.EXTRA_SOURCE_DATE_LABEL, sourceDateLabel)
                .putString(ClassScheduler.EXTRA_USER_DISPLAY_NAME, userDisplayName)
                .putBoolean(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, triggeredByAutoJoin)
                .putString(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID, wakeTestRunId)
                .putString(AlarmFallbackWorker.KEY_REASON, reason)
                .build()
            val req = OneTimeWorkRequestBuilder<AlarmFallbackWorker>()
                .setInputData(input)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
            WorkManager.getInstance(context).enqueue(req)
        }
    }
}

class AlarmFallbackWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val classId = inputData.getString(ClassScheduler.EXTRA_CLASS_ID) ?: return Result.failure()
        val classTitle = inputData.getString(ClassScheduler.EXTRA_CLASS_TITLE) ?: "کلاس آنلاین LMS"
        val joinUrl = inputData.getString(ClassScheduler.EXTRA_JOIN_URL) ?: return Result.failure()
        val startTime = inputData.getLong(ClassScheduler.EXTRA_START_TIME, 0L)
        val endTime = inputData.getLong(ClassScheduler.EXTRA_END_TIME, 0L)
        val isLateJoin = inputData.getBoolean(ClassScheduler.EXTRA_LATE_JOIN, false)
        val sourceDateLabel = inputData.getString(ClassScheduler.EXTRA_SOURCE_DATE_LABEL).orEmpty()
        val userDisplayName = inputData.getString(ClassScheduler.EXTRA_USER_DISPLAY_NAME).orEmpty()
        val triggeredByAutoJoin = inputData.getBoolean(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, true)
        val wakeTestRunId = inputData.getString(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID).orEmpty()
        val reason = inputData.getString(KEY_REASON).orEmpty()

        val app = applicationContext as? LmsAssistantApp
        val settings = app?.container?.settingsStore?.getCurrent()
        val persistedSession = if (classId == ClassScheduler.WAKE_TEST_CLASS_ID) {
            null
        } else {
            app?.container?.repository?.getSessionById(classId)
        }
        val serverNowMillis = app?.container?.lmsClient?.serverClock?.adjustedNowMillis()
            ?: System.currentTimeMillis()
        val guard = ClassScheduler.evaluateAlarmFireGuard(
            classId = classId,
            startTimeMillis = persistedSession?.startTimeMillis?.takeIf { it > 0L } ?: startTime,
            endTimeMillis = persistedSession?.endTimeMillis?.takeIf { it > 0L } ?: endTime,
            isServiceRunning = ClassAssistantService.activeState.value.isRunning,
            serverNowMillis = serverNowMillis,
            globalAutoJoinEnabled = settings?.autoJoinEnabled ?: true,
            sessionAutoJoinEnabled = persistedSession?.autoJoinEnabled ?: true,
            userStatus = persistedSession?.userStatus ?: UserAttendanceStatus.IDLE
        )
        if (guard is ClassScheduler.AlarmFireGuardResult.Skip) {
            app?.container?.repository?.log(
                LogCategory.SCHEDULE,
                guard.reasonFa,
                classTitle = classTitle
            )
            return Result.success()
        }

        val serviceIntent = Intent(applicationContext, ClassAssistantService::class.java).apply {
            action = ClassAssistantService.ACTION_START_SESSION
            putExtra(ClassScheduler.EXTRA_CLASS_ID, classId)
            putExtra(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
            putExtra(ClassScheduler.EXTRA_JOIN_URL, joinUrl)
            putExtra(ClassScheduler.EXTRA_START_TIME, startTime)
            putExtra(ClassScheduler.EXTRA_END_TIME, endTime)
            putExtra(ClassScheduler.EXTRA_LATE_JOIN, isLateJoin)
            putExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL, sourceDateLabel)
            putExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME, userDisplayName)
            putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, triggeredByAutoJoin)
            if (wakeTestRunId.isNotBlank()) {
                putExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID, wakeTestRunId)
            }
        }
        return try {
            ContextCompat.startForegroundService(applicationContext, serviceIntent)
            app?.container?.repository?.log(
                LogCategory.SCHEDULE,
                "اجرای جایگزین آلارم موفق بود و سرویس پیش‌زمینه آغاز شد.",
                classTitle = classTitle
            )
            Result.success()
        } catch (e: Exception) {
            app?.container?.repository?.log(
                LogCategory.ERROR,
                "اجرای جایگزین آلارم هم مسدود شد (${e.javaClass.simpleName}; علت اولیه: $reason). لطفاً معافیت باتری را فعال کنید و از اعلان وارد شوید.",
                classTitle = classTitle
            )
            ClassAssistantService.postHighPrioritySessionAlert(
                context = applicationContext,
                classId = classId,
                classTitle = classTitle,
                joinUrl = joinUrl,
                startTimeMillis = startTime,
                endTimeMillis = endTime,
                isManualMode = false,
                messageText = "شروع خودکار مسدود شد؛ برای ورود به کلاس روی این اعلان بزنید.",
                isLateJoin = isLateJoin,
                sourceDateLabel = sourceDateLabel,
                userDisplayName = userDisplayName,
                triggeredByAutoJoin = triggeredByAutoJoin
            )
            Result.success()
        }
    }

    companion object {
        const val KEY_REASON = "fallback_reason"
    }
}

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val supported = buildSet {
            add(Intent.ACTION_BOOT_COMPLETED)
            add(Intent.ACTION_MY_PACKAGE_REPLACED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED)
            }
            add(Intent.ACTION_TIME_CHANGED)
            add(Intent.ACTION_TIMEZONE_CHANGED)
        }
        if (action !in supported) return
        val pending = goAsync()
        val app = context.applicationContext as? LmsAssistantApp
        if (app == null) {
            pending.finish()
            return
        }
        val clockChanged = action == Intent.ACTION_TIME_CHANGED || action == Intent.ACTION_TIMEZONE_CHANGED
        if (clockChanged) {
            app.container.lmsClient.serverClock.resetToDeviceClock()
        }
        app.rescheduleFromStorage(resetServerClock = clockChanged) {
            pending.finish()
        }
    }
}

class ScheduleSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as? LmsAssistantApp ?: return Result.failure()
        val settings = app.container.settingsStore.getCurrent()
        if (!settings.autoJoinEnabled) return Result.success()

        val synced = if (app.container.credentialVault.hasCredentials()) {
            app.container.syncScheduleSilently()
        } else {
            false
        }
        if (!synced) {
            val cachedSessions = app.container.repository.getLiveSessions()
            ClassScheduler.scheduleAllUpcoming(
                context = applicationContext,
                sessions = cachedSessions,
                autoJoinEnabled = settings.autoJoinEnabled,
                enqueueBackupWorker = false,
                serverClock = app.container.lmsClient.serverClock
            )
        }
        return Result.success()
    }
}
