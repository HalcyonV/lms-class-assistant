package com.example.scheduler

import android.Manifest
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.example.LmsAssistantApp
import com.example.domain.ClassSession
import com.example.domain.LogCategory
import com.example.domain.ScheduledAlarmEntry
import com.example.domain.SchedulerSnapshot
import com.example.domain.SessionStatus
import com.example.service.ClassAssistantService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.TimeUnit

data class ScheduleSummary(
    val scheduledCount: Int,
    val exactCount: Int,
    val inexactCount: Int,
    val exactPermissionMissing: Boolean
)

object ClassScheduler {
    const val EXTRA_CLASS_ID = "extra_class_id"
    const val EXTRA_CLASS_TITLE = "extra_class_title"
    const val EXTRA_JOIN_URL = "extra_join_url"
    const val EXTRA_START_TIME = "extra_start_time"
    const val EXTRA_END_TIME = "extra_end_time"
    const val EXTRA_MANUAL_MODE = "extra_manual_mode"
    const val PRE_JOIN_LEAD_MINUTES = 3
    const val PRE_JOIN_LEAD_MILLIS = PRE_JOIN_LEAD_MINUTES * 60_000L
    private const val PREFS_ALARM_IDS = "lms_scheduled_ids"
    private const val KEY_IDS = "ids"
    private const val KEY_ENTRIES = "alarm_entries_v2"
    private const val PERIODIC_WORK_NAME = "ui_lms_periodic_sync"

    private val _snapshotFlow = MutableStateFlow(SchedulerSnapshot())
    val snapshotFlow: StateFlow<SchedulerSnapshot> = _snapshotFlow.asStateFlow()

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

    fun refreshSnapshot(context: Context, autoJoinEnabled: Boolean) {
        val savedEntries = loadPersistedEntries(context)
        _snapshotFlow.value = SchedulerSnapshot(
            entries = savedEntries,
            exactAlarmGranted = canScheduleExactAlarms(context),
            notificationsGranted = isNotificationPermissionGranted(context),
            batteryUnrestricted = isBatteryUnrestricted(context),
            autoJoinEnabled = autoJoinEnabled,
            lastUpdatedMillis = System.currentTimeMillis()
        )
    }

    fun scheduleAllUpcoming(
        context: Context,
        sessions: List<ClassSession>,
        autoJoinEnabled: Boolean
    ): ScheduleSummary {
        cancelAllAlarms(context)
        val useExact = canScheduleExactAlarms(context)
        if (!autoJoinEnabled) {
            refreshSnapshot(context, autoJoinEnabled = false)
            return ScheduleSummary(0, 0, 0, exactPermissionMissing = !useExact)
        }

        val now = System.currentTimeMillis()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val savedIds = mutableSetOf<String>()
        val encodedEntries = mutableSetOf<String>()
        val entryMap = LinkedHashMap<String, ScheduledAlarmEntry>()
        var exactCount = 0
        var inexactCount = 0

        for (session in sessions) {
            if (session.isDryRun || !session.autoJoinEnabled) continue
            val isEnded = if (session.endTimeMillis > 0L) {
                session.endTimeMillis <= now
            } else {
                (session.startTimeMillis + 3 * 60 * 60_000L) <= now
            }
            if (isEnded) continue
            if (session.status == SessionStatus.COMPLETED || session.status == SessionStatus.CANCELLED) continue

            // Pre-join 3 minutes before class start so login & listen-only connection complete on time
            val triggerAt = (session.startTimeMillis - PRE_JOIN_LEAD_MILLIS).coerceAtLeast(now + 5_000L)
            val intent = Intent(context, ClassAlarmReceiver::class.java).apply {
                putExtra(EXTRA_CLASS_ID, session.id)
                putExtra(EXTRA_CLASS_TITLE, session.title)
                putExtra(EXTRA_JOIN_URL, session.joinUrl)
                putExtra(EXTRA_START_TIME, session.startTimeMillis)
                putExtra(EXTRA_END_TIME, session.endTimeMillis)
            }
            val requestCode = session.id.hashCode()
            val pi = PendingIntent.getBroadcast(
                context,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val scheduledExact = try {
                if (useExact) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    true
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                    false
                }
            } catch (_: SecurityException) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAt, pi)
                false
            }
            if (scheduledExact) exactCount++ else inexactCount++
            savedIds.add(session.id)
            encodedEntries.add("${session.id}|$triggerAt|$scheduledExact")
            entryMap[session.id] = ScheduledAlarmEntry(
                classId = session.id,
                triggerAtMillis = triggerAt,
                isExact = scheduledExact
            )
        }

        context.getSharedPreferences(PREFS_ALARM_IDS, Context.MODE_PRIVATE)
            .edit()
            .putStringSet(KEY_IDS, savedIds)
            .putStringSet(KEY_ENTRIES, encodedEntries)
            .apply()

        _snapshotFlow.value = SchedulerSnapshot(
            entries = entryMap,
            exactAlarmGranted = useExact,
            notificationsGranted = isNotificationPermissionGranted(context),
            batteryUnrestricted = isBatteryUnrestricted(context),
            autoJoinEnabled = true,
            lastUpdatedMillis = System.currentTimeMillis()
        )

        schedulePeriodicBackupWorker(context)
        return ScheduleSummary(
            scheduledCount = exactCount + inexactCount,
            exactCount = exactCount,
            inexactCount = inexactCount,
            exactPermissionMissing = !useExact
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
            if (trigger + 120 * 60_000L < now) continue
            map[id] = ScheduledAlarmEntry(id, trigger, isExact)
        }
        return map
    }

    fun cancelAllAlarms(context: Context) {
        val prefs = context.getSharedPreferences(PREFS_ALARM_IDS, Context.MODE_PRIVATE)
        val existingIds = prefs.getStringSet(KEY_IDS, emptySet()).orEmpty()
        val am = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        for (id in existingIds) {
            val intent = Intent(context, ClassAlarmReceiver::class.java)
            val pi = PendingIntent.getBroadcast(
                context,
                id.hashCode(),
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pi != null) {
                am.cancel(pi)
                pi.cancel()
            }
        }
        prefs.edit().remove(KEY_IDS).remove(KEY_ENTRIES).apply()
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
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC_WORK_NAME)
    }
}

class ClassAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val classId = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID) ?: return
        val classTitle = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE) ?: "کلاس آنلاین LMS"
        val joinUrl = intent.getStringExtra(ClassScheduler.EXTRA_JOIN_URL) ?: return
        val startTime = intent.getLongExtra(ClassScheduler.EXTRA_START_TIME, 0L)
        val endTime = intent.getLongExtra(ClassScheduler.EXTRA_END_TIME, 0L)

        val serviceIntent = Intent(context, ClassAssistantService::class.java).apply {
            action = ClassAssistantService.ACTION_START_SESSION
            putExtra(ClassScheduler.EXTRA_CLASS_ID, classId)
            putExtra(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
            putExtra(ClassScheduler.EXTRA_JOIN_URL, joinUrl)
            putExtra(ClassScheduler.EXTRA_START_TIME, startTime)
            putExtra(ClassScheduler.EXTRA_END_TIME, endTime)
        }
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
        } catch (_: Exception) {
            // Android 12+ background FGS restriction fallback handled gracefully by WorkManager
        }
    }
}

class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        val pending = goAsync()
        val app = context.applicationContext as? LmsAssistantApp
        if (app == null) {
            pending.finish()
            return
        }
        app.rescheduleFromStorage {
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

        val sessions = app.container.repository.getLiveSessions()
        ClassScheduler.scheduleAllUpcoming(applicationContext, sessions, settings.autoJoinEnabled)

        if (app.container.credentialVault.hasCredentials()) {
            val result = app.container.syncScheduleSilently()
            if (!result) {
                app.container.repository.log(
                    LogCategory.SCHEDULE,
                    "بررسی پس‌زمینه برنامه نیاز به ورود دستی یا شبکه دارد."
                )
            }
        }
        return Result.success()
    }
}
