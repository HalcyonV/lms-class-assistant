package com.example.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.example.LmsAssistantApp
import com.example.R
import com.example.domain.LogCategory
import com.example.domain.SessionStatus
import com.example.domain.UserAttendanceStatus
import com.example.scheduler.ClassScheduler
import com.example.session.SessionActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class ActiveSessionState(
    val isRunning: Boolean = false,
    val classId: String? = null,
    val classTitle: String = "",
    val joinUrl: String = "",
    val startTimeMillis: Long = 0L,
    val endTimeMillis: Long = 0L,
    val statusText: String = "",
    val greetingSent: Boolean = false,
    val closingSent: Boolean = false,
    val isManualMode: Boolean = false,
    val isLateJoin: Boolean = false,
    val sourceDateLabel: String = "",
    val userDisplayName: String = ""
)

/**
 * Foreground service keeping an active notification with a Stop button while
 * joining/monitoring a BigBlueButton session in listener-only mode.
 */
class ClassAssistantService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureNotificationChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                stopSessionGracefully()
                return START_NOT_STICKY
            }
            ACTION_STOP_COMPLETED -> {
                val classId = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID)
                val classTitle = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE)
                stopSessionCompleted(classId, classTitle)
                return START_NOT_STICKY
            }
            ACTION_UPDATE_STATUS -> {
                val status = intent.getStringExtra(EXTRA_STATUS_TEXT) ?: return START_STICKY
                val greetingSent = intent.getBooleanExtra(EXTRA_GREETING_SENT, _activeState.value.greetingSent)
                val closingSent = intent.getBooleanExtra(EXTRA_CLOSING_SENT, _activeState.value.closingSent)
                _activeState.value = _activeState.value.copy(
                    statusText = status,
                    greetingSent = greetingSent,
                    closingSent = closingSent
                )
                updateNotification(_activeState.value)
                return START_STICKY
            }
            ACTION_START_SESSION -> {
                val classId = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID) ?: return START_NOT_STICKY
                val classTitle = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE) ?: "کلاس آنلاین LMS"
                val joinUrl = intent.getStringExtra(ClassScheduler.EXTRA_JOIN_URL) ?: return START_NOT_STICKY
                val startTime = intent.getLongExtra(ClassScheduler.EXTRA_START_TIME, 0L)
                val endTime = intent.getLongExtra(ClassScheduler.EXTRA_END_TIME, 0L)
                val isManualMode = intent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, false)
                val isLateJoin = intent.getBooleanExtra(ClassScheduler.EXTRA_LATE_JOIN, false) &&
                    classId != ClassScheduler.WAKE_TEST_CLASS_ID
                val sourceDateLabel = intent.getStringExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL).orEmpty()
                val userDisplayName = intent.getStringExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME).orEmpty()
                val triggeredByAutoJoin = intent.getBooleanExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, false)
                val wakeTestRunId = intent.getStringExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID).orEmpty()

                val newState = ActiveSessionState(
                    isRunning = true,
                    classId = classId,
                    classTitle = classTitle,
                    joinUrl = joinUrl,
                    startTimeMillis = startTime,
                    endTimeMillis = endTime,
                    statusText = if (isManualMode) "حالت دستی • پیام خودکار و فقط شنونده" else "در حال پیوستن به کلاس (فقط شنونده)",
                    isManualMode = isManualMode,
                    isLateJoin = isLateJoin,
                    sourceDateLabel = sourceDateLabel,
                    userDisplayName = userDisplayName
                )
                _activeState.value = newState

                val notification = buildNotification(newState)
                try {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(
                            NOTIFICATION_ID,
                            notification,
                            ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                        )
                    } else {
                        startForeground(NOTIFICATION_ID, notification)
                    }
                } catch (e: Exception) {
                    _activeState.value = ActiveSessionState(isRunning = false)
                    val errDetail = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}"
                    if (classId == ClassScheduler.WAKE_TEST_CLASS_ID) {
                        ClassScheduler.tryRecordWakeTestOutcome(
                            context = this,
                            runId = wakeTestRunId,
                            status = com.example.scheduler.WakeTestStatus.FAILED,
                            detailFa = "شروع سرویس پیش‌زمینه ناموفق بود ($errDetail)."
                        )
                    }
                    serviceScope.launch {
                        val app = applicationContext as? LmsAssistantApp
                        if (classId != ClassScheduler.WAKE_TEST_CLASS_ID) {
                            app?.container?.repository?.updateUserAttendance(
                                classId,
                                UserAttendanceStatus.ERROR,
                                SessionStatus.ERROR
                            )
                        }
                        app?.container?.repository?.log(
                            LogCategory.ERROR,
                            "شروع سرویس پیش‌زمینه ناموفق بود ($errDetail). اعلان فوری برای ورود دستی نمایش داده شد.",
                            classTitle = classTitle
                        )
                    }
                    postHighPrioritySessionAlert(
                        context = this,
                        classId = classId,
                        classTitle = classTitle,
                        joinUrl = joinUrl,
                        startTimeMillis = startTime,
                        endTimeMillis = endTime,
                        isManualMode = isManualMode,
                        messageText = "زمان کلاس فرا رسیده است؛ برای ورود دستی لمس کنید.",
                        isLateJoin = isLateJoin,
                        sourceDateLabel = sourceDateLabel,
                        userDisplayName = userDisplayName,
                        triggeredByAutoJoin = triggeredByAutoJoin,
                        wakeTestRunId = wakeTestRunId
                    )
                    stopSelf()
                    return START_NOT_STICKY
                }

                serviceScope.launch {
                    val app = applicationContext as? LmsAssistantApp
                    app?.container?.repository?.updateUserAttendance(
                        classId,
                        UserAttendanceStatus.JOINING,
                        SessionStatus.JOINING
                    )
                    app?.container?.repository?.log(
                        LogCategory.SESSION,
                        if (isManualMode) "ورود دستی به جلسه آغاز شد (پیام خودکار + فقط شنونده)." else "سرویس پیش‌زمینه برای ورود فقط‌شنونده به کلاس شروع به کار کرد.",
                        classTitle = classTitle
                    )
                }

                // Build alarm-grade full-screen intent notification so locked/sleeping screens auto-open SessionActivity without tapping
                val launchIntent = buildSessionOpenIntent(
                    context = this,
                    classId = classId,
                    classTitle = classTitle,
                    joinUrl = joinUrl,
                    startTimeMillis = startTime,
                    endTimeMillis = endTime,
                    isManualMode = isManualMode,
                    isLateJoin = isLateJoin,
                    sourceDateLabel = sourceDateLabel,
                    userDisplayName = userDisplayName,
                    triggeredByAutoJoin = triggeredByAutoJoin,
                    wakeTestRunId = wakeTestRunId
                )
                val fullScreenAllowed = ClassScheduler.canUseFullScreenIntent(this)
                if (triggeredByAutoJoin && !isManualMode) {
                    postFullScreenAlarmNotification(
                        context = this,
                        classId = classId,
                        classTitle = classTitle,
                        joinUrl = joinUrl,
                        startTimeMillis = startTime,
                        endTimeMillis = endTime,
                        isManualMode = false,
                        messageText = "زمان کلاس فرا رسید — ورود خودکار در حال انجام است.",
                        isLateJoin = isLateJoin,
                        sourceDateLabel = sourceDateLabel,
                        userDisplayName = userDisplayName,
                        triggeredByAutoJoin = true,
                        wakeTestRunId = wakeTestRunId
                    )
                }
                val directLaunched = try {
                    startActivity(launchIntent)
                    true
                } catch (e: Exception) {
                    val errDetail = "${e.javaClass.simpleName}: ${e.message.orEmpty().take(120)}"
                    val fallbackNote = if (fullScreenAllowed) {
                        "اعلان تمام‌صفحه روی صفحه قفل ارسال شد."
                    } else {
                        "مجوز نمایش تمام‌صفحه خاموش است — اعلان فوری ارسال شد؛ برای باز شدن خودکار روی قفل، این مجوز را فعال کنید."
                    }
                    if (classId == ClassScheduler.WAKE_TEST_CLASS_ID && !fullScreenAllowed) {
                        ClassScheduler.tryRecordWakeTestOutcome(
                            context = this,
                            runId = wakeTestRunId,
                            status = com.example.scheduler.WakeTestStatus.FAILED,
                            detailFa = "باز شدن خودکار صفحه جلسه مسدود شد ($errDetail) و مجوز نمایش تمام‌صفحه خاموش است."
                        )
                    }
                    serviceScope.launch {
                        val app = applicationContext as? LmsAssistantApp
                        app?.container?.repository?.log(
                            LogCategory.ERROR,
                            "باز شدن مستقیم صفحه جلسه از پس‌زمینه محدود شد ($errDetail). $fallbackNote",
                            classTitle = classTitle
                        )
                    }
                    if (isManualMode) {
                        postFullScreenAlarmNotification(
                            context = this,
                            classId = classId,
                            classTitle = classTitle,
                            joinUrl = joinUrl,
                            startTimeMillis = startTime,
                            endTimeMillis = endTime,
                            isManualMode = true,
                            messageText = "کلاس شروع شد — برای باز کردن صفحه جلسه لمس کنید.",
                            isLateJoin = isLateJoin,
                            sourceDateLabel = sourceDateLabel,
                            userDisplayName = userDisplayName,
                            wakeTestRunId = wakeTestRunId
                        )
                    }
                    false
                }
                if (directLaunched && !isManualMode && !fullScreenAllowed) {
                    serviceScope.launch {
                        val app = applicationContext as? LmsAssistantApp
                        app?.container?.repository?.log(
                            LogCategory.SCHEDULE,
                            "توجه: مجوز «نمایش تمام‌صفحه روی صفحه قفل» خاموش است؛ برای اطمینان از باز شدن خودکار هنگام قفل بودن گوشی آن را فعال کنید.",
                            classTitle = classTitle
                        )
                    }
                }
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun stopSessionGracefully() {
        val current = _activeState.value
        _activeState.value = ActiveSessionState(isRunning = false)
        cancelAlarmAlert(this)
        _stopSignal.value = System.currentTimeMillis()

        serviceScope.launch {
            val app = applicationContext as? LmsAssistantApp
            if (current.classId != null) {
                // User exit MUST NEVER mark the class COMPLETED or alter serverStatus!
                app?.container?.repository?.markUserLeftSession(current.classId)
                app?.container?.repository?.log(
                    LogCategory.SESSION,
                    "کاربر از جلسه خارج شد (وضعیت کلاس در سرور دست‌نخورده ماند).",
                    classTitle = current.classTitle
                )
            }
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun stopSessionCompleted(explicitClassId: String?, explicitClassTitle: String?) {
        val current = _activeState.value
        val targetClassId = explicitClassId?.takeIf { it.isNotBlank() } ?: current.classId
        _activeState.value = ActiveSessionState(isRunning = false)
        cancelAlarmAlert(this)
        _stopSignal.value = System.currentTimeMillis()

        if (!targetClassId.isNullOrBlank() && targetClassId != ClassScheduler.WAKE_TEST_CLASS_ID) {
            serviceScope.launch {
                val app = applicationContext as? LmsAssistantApp
                // Only called on explicit instructor end confirmed in BBB
                app?.container?.repository?.markEndedByInstructor(targetClassId)
            }
        }

        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun updateNotification(state: ActiveSessionState) {
        if (!state.isRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun buildNotification(state: ActiveSessionState): Notification {
        val openIntent = buildSessionOpenIntent(
            context = this,
            classId = state.classId.orEmpty(),
            classTitle = state.classTitle,
            joinUrl = state.joinUrl,
            startTimeMillis = state.startTimeMillis,
            endTimeMillis = state.endTimeMillis,
            isManualMode = state.isManualMode,
            isLateJoin = state.isLateJoin,
            sourceDateLabel = state.sourceDateLabel,
            userDisplayName = state.userDisplayName
        )
        val openPending = PendingIntent.getActivity(
            this,
            101,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, ClassAssistantService::class.java).apply {
            action = ACTION_STOP
        }
        val stopPending = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(state.classTitle.ifBlank { getString(R.string.notification_default_title) })
            .setContentText(state.statusText.ifBlank { getString(R.string.notification_default_text) })
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openPending)
            .addAction(0, getString(R.string.notification_open_action), openPending)
            .addAction(0, getString(R.string.notification_stop_action), stopPending)
            .build()
    }

    override fun onDestroy() {
        serviceScope.cancel()
        super.onDestroy()
    }

    companion object {
        const val CHANNEL_ID = "ui_lms_class_assistant_channel"
        const val ALERT_CHANNEL_ID = "ui_lms_class_alarm_fullscreen_v2"
        const val NOTIFICATION_ID = 4101
        const val ALERT_NOTIFICATION_ID = 4102
        const val ACTION_START_SESSION = "com.example.action.START_SESSION"
        const val ACTION_STOP = "com.example.action.STOP_SESSION"
        const val ACTION_STOP_COMPLETED = "com.example.action.STOP_COMPLETED"
        const val ACTION_UPDATE_STATUS = "com.example.action.UPDATE_STATUS"
        const val EXTRA_STATUS_TEXT = "extra_status_text"
        const val EXTRA_GREETING_SENT = "extra_greeting_sent"
        const val EXTRA_CLOSING_SENT = "extra_closing_sent"

        private val _activeState = MutableStateFlow(ActiveSessionState())
        val activeState: StateFlow<ActiveSessionState> = _activeState.asStateFlow()

        private val _stopSignal = MutableStateFlow(0L)
        val stopSignal: StateFlow<Long> = _stopSignal.asStateFlow()

        fun buildSessionOpenIntent(
            context: Context,
            classId: String,
            classTitle: String,
            joinUrl: String,
            startTimeMillis: Long,
            endTimeMillis: Long,
            isManualMode: Boolean,
            isLateJoin: Boolean = false,
            sourceDateLabel: String = "",
            userDisplayName: String = "",
            triggeredByAutoJoin: Boolean = false,
            wakeTestRunId: String = ""
        ): Intent = Intent(context, SessionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(ClassScheduler.EXTRA_CLASS_ID, classId)
            putExtra(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
            putExtra(ClassScheduler.EXTRA_JOIN_URL, joinUrl)
            putExtra(ClassScheduler.EXTRA_START_TIME, startTimeMillis)
            putExtra(ClassScheduler.EXTRA_END_TIME, endTimeMillis)
            putExtra(ClassScheduler.EXTRA_MANUAL_MODE, isManualMode)
            putExtra(ClassScheduler.EXTRA_LATE_JOIN, isLateJoin)
            putExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL, sourceDateLabel)
            putExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME, userDisplayName)
            putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, triggeredByAutoJoin)
            if (wakeTestRunId.isNotBlank()) {
                putExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID, wakeTestRunId)
            }
        }

        fun ensureNotificationChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                if (nm.getNotificationChannel(CHANNEL_ID) == null) {
                    val channel = NotificationChannel(
                        CHANNEL_ID,
                        context.getString(R.string.notification_channel_name),
                        NotificationManager.IMPORTANCE_LOW
                    ).apply {
                        description = context.getString(R.string.notification_channel_desc)
                        setShowBadge(false)
                    }
                    nm.createNotificationChannel(channel)
                }
                if (nm.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
                    val alertChannel = NotificationChannel(
                        ALERT_CHANNEL_ID,
                        "آلارم تمام‌صفحه ورود به کلاس",
                        NotificationManager.IMPORTANCE_HIGH
                    ).apply {
                        description = "باز شدن خودکار صفحه جلسه روی قفل گوشی در زمان شروع کلاس"
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        enableVibration(true)
                        setShowBadge(true)
                    }
                    nm.createNotificationChannel(alertChannel)
                }
            }
        }

        /**
         * Builds a high-priority CATEGORY_ALARM notification carrying a full-screen intent
         * so locked or screen-off Android devices automatically display [SessionActivity]
         * without requiring the user to unlock the phone or tap the notification.
         */
        fun buildFullScreenAlarmNotification(
            context: Context,
            classId: String,
            classTitle: String,
            joinUrl: String,
            startTimeMillis: Long,
            endTimeMillis: Long,
            isManualMode: Boolean,
            messageText: String,
            isLateJoin: Boolean = false,
            sourceDateLabel: String = "",
            userDisplayName: String = "",
            triggeredByAutoJoin: Boolean = false,
            wakeTestRunId: String = ""
        ): Notification {
            ensureNotificationChannel(context)
            val openIntent = buildSessionOpenIntent(
                context = context,
                classId = classId,
                classTitle = classTitle,
                joinUrl = joinUrl,
                startTimeMillis = startTimeMillis,
                endTimeMillis = endTimeMillis,
                isManualMode = isManualMode,
                isLateJoin = isLateJoin,
                sourceDateLabel = sourceDateLabel,
                userDisplayName = userDisplayName,
                triggeredByAutoJoin = triggeredByAutoJoin,
                wakeTestRunId = wakeTestRunId
            )
            val openPending = PendingIntent.getActivity(
                context,
                (ClassScheduler.stableRequestCode(classId) xor 0x2000) and 0x7fffffff,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return NotificationCompat.Builder(context, ALERT_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_launcher_foreground)
                .setContentTitle(classTitle.ifBlank { context.getString(R.string.notification_default_title) })
                .setContentText(messageText)
                .setStyle(NotificationCompat.BigTextStyle().bigText(messageText))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setContentIntent(openPending)
                .setFullScreenIntent(openPending, true)
                .addAction(0, context.getString(R.string.notification_open_action), openPending)
                .build()
        }

        fun postFullScreenAlarmNotification(
            context: Context,
            classId: String,
            classTitle: String,
            joinUrl: String,
            startTimeMillis: Long,
            endTimeMillis: Long,
            isManualMode: Boolean,
            messageText: String,
            isLateJoin: Boolean = false,
            sourceDateLabel: String = "",
            userDisplayName: String = "",
            triggeredByAutoJoin: Boolean = false,
            wakeTestRunId: String = ""
        ) {
            runCatching {
                val notification = buildFullScreenAlarmNotification(
                    context = context,
                    classId = classId,
                    classTitle = classTitle,
                    joinUrl = joinUrl,
                    startTimeMillis = startTimeMillis,
                    endTimeMillis = endTimeMillis,
                    isManualMode = isManualMode,
                    messageText = messageText,
                    isLateJoin = isLateJoin,
                    sourceDateLabel = sourceDateLabel,
                    userDisplayName = userDisplayName,
                    triggeredByAutoJoin = triggeredByAutoJoin,
                    wakeTestRunId = wakeTestRunId
                )
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(ALERT_NOTIFICATION_ID, notification)
            }
        }

        /**
         * Posts a high-priority alarm notification with full-screen intent for lock-screen launch
         * whenever background foreground-service start or activity launch is restricted by the OS.
         */
        fun postHighPrioritySessionAlert(
            context: Context,
            classId: String,
            classTitle: String,
            joinUrl: String,
            startTimeMillis: Long,
            endTimeMillis: Long,
            isManualMode: Boolean,
            messageText: String,
            isLateJoin: Boolean = false,
            sourceDateLabel: String = "",
            userDisplayName: String = "",
            triggeredByAutoJoin: Boolean = false,
            wakeTestRunId: String = ""
        ) {
            postFullScreenAlarmNotification(
                context = context,
                classId = classId,
                classTitle = classTitle,
                joinUrl = joinUrl,
                startTimeMillis = startTimeMillis,
                endTimeMillis = endTimeMillis,
                isManualMode = isManualMode,
                messageText = messageText,
                isLateJoin = isLateJoin,
                sourceDateLabel = sourceDateLabel,
                userDisplayName = userDisplayName,
                triggeredByAutoJoin = triggeredByAutoJoin,
                wakeTestRunId = wakeTestRunId
            )
        }

        fun cancelAlarmAlert(context: Context) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(ALERT_NOTIFICATION_ID)
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ClassAssistantService::class.java).apply {
                action = ACTION_STOP
            }
            val started = runCatching { context.startService(intent) }.isSuccess
            if (!started) {
                _activeState.value = ActiveSessionState(isRunning = false)
                _stopSignal.value = System.currentTimeMillis()
            }
        }

        fun stopCompleted(context: Context, classId: String, classTitle: String) {
            cancelAlarmAlert(context)
            val intent = Intent(context, ClassAssistantService::class.java).apply {
                action = ACTION_STOP_COMPLETED
                putExtra(ClassScheduler.EXTRA_CLASS_ID, classId)
                putExtra(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
            }
            val started = runCatching { context.startService(intent) }.isSuccess
            if (!started) {
                _activeState.value = ActiveSessionState(isRunning = false)
                _stopSignal.value = System.currentTimeMillis()
            }
        }

        fun updateStatus(
            context: Context,
            statusText: String,
            greetingSent: Boolean? = null,
            closingSent: Boolean? = null
        ) {
            if (!_activeState.value.isRunning) return
            val intent = Intent(context, ClassAssistantService::class.java).apply {
                action = ACTION_UPDATE_STATUS
                putExtra(EXTRA_STATUS_TEXT, statusText)
                if (greetingSent != null) putExtra(EXTRA_GREETING_SENT, greetingSent)
                if (closingSent != null) putExtra(EXTRA_CLOSING_SENT, closingSent)
            }
            runCatching { context.startService(intent) }
        }
    }
}
