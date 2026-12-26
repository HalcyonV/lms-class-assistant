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
    val isManualMode: Boolean = false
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

                val newState = ActiveSessionState(
                    isRunning = true,
                    classId = classId,
                    classTitle = classTitle,
                    joinUrl = joinUrl,
                    startTimeMillis = startTime,
                    endTimeMillis = endTime,
                    statusText = if (isManualMode) "حالت دستی • پیام خودکار و فقط شنونده" else "در حال پیوستن به کلاس (فقط شنونده)",
                    isManualMode = isManualMode
                )
                _activeState.value = newState

                val notification = buildNotification(newState)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    startForeground(
                        NOTIFICATION_ID,
                        notification,
                        ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
                    )
                } else {
                    startForeground(NOTIFICATION_ID, notification)
                }

                serviceScope.launch {
                    val app = applicationContext as? LmsAssistantApp
                    app?.container?.repository?.updateSessionStatus(classId, SessionStatus.JOINING)
                    app?.container?.repository?.log(
                        LogCategory.SESSION,
                        if (isManualMode) "ورود دستی به جلسه آغاز شد (پیام خودکار + فقط شنونده)." else "سرویس پیش‌زمینه برای ورود فقط‌شنونده به کلاس شروع به کار کرد.",
                        classTitle = classTitle
                    )
                }

                // Launch the listener-only WebView session activity
                val launchIntent = Intent(this, SessionActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra(ClassScheduler.EXTRA_CLASS_ID, classId)
                    putExtra(ClassScheduler.EXTRA_CLASS_TITLE, classTitle)
                    putExtra(ClassScheduler.EXTRA_JOIN_URL, joinUrl)
                    putExtra(ClassScheduler.EXTRA_START_TIME, startTime)
                    putExtra(ClassScheduler.EXTRA_END_TIME, endTime)
                    putExtra(ClassScheduler.EXTRA_MANUAL_MODE, isManualMode)
                }
                try {
                    startActivity(launchIntent)
                } catch (_: Exception) {
                    // User can still tap notification "باز کردن جلسه"
                }
                return START_STICKY
            }
        }
        return START_NOT_STICKY
    }

    private fun stopSessionGracefully() {
        val current = _activeState.value
        _activeState.value = ActiveSessionState(isRunning = false)
        _stopSignal.value = System.currentTimeMillis()

        serviceScope.launch {
            val app = applicationContext as? LmsAssistantApp
            if (current.classId != null) {
                app?.container?.repository?.updateSessionStatus(
                    current.classId,
                    if (current.closingSent) SessionStatus.COMPLETED else SessionStatus.CANCELLED
                )
                app?.container?.repository?.log(
                    LogCategory.SESSION,
                    "سرویس دستیار با درخواست کاربر متوقف شد.",
                    classTitle = current.classTitle
                )
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
        stopSelf()
    }

    private fun updateNotification(state: ActiveSessionState) {
        if (!state.isRunning) return
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(state))
    }

    private fun buildNotification(state: ActiveSessionState): Notification {
        val openIntent = Intent(this, SessionActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra(ClassScheduler.EXTRA_CLASS_ID, state.classId)
            putExtra(ClassScheduler.EXTRA_CLASS_TITLE, state.classTitle)
            putExtra(ClassScheduler.EXTRA_JOIN_URL, state.joinUrl)
            putExtra(ClassScheduler.EXTRA_START_TIME, state.startTimeMillis)
            putExtra(ClassScheduler.EXTRA_END_TIME, state.endTimeMillis)
            putExtra(ClassScheduler.EXTRA_MANUAL_MODE, state.isManualMode)
        }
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
        const val NOTIFICATION_ID = 4101
        const val ACTION_START_SESSION = "com.example.action.START_SESSION"
        const val ACTION_STOP = "com.example.action.STOP_SESSION"
        const val ACTION_UPDATE_STATUS = "com.example.action.UPDATE_STATUS"
        const val EXTRA_STATUS_TEXT = "extra_status_text"
        const val EXTRA_GREETING_SENT = "extra_greeting_sent"
        const val EXTRA_CLOSING_SENT = "extra_closing_sent"

        private val _activeState = MutableStateFlow(ActiveSessionState())
        val activeState: StateFlow<ActiveSessionState> = _activeState.asStateFlow()

        private val _stopSignal = MutableStateFlow(0L)
        val stopSignal: StateFlow<Long> = _stopSignal.asStateFlow()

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
            }
        }

        fun stop(context: Context) {
            val intent = Intent(context, ClassAssistantService::class.java).apply {
                action = ACTION_STOP
            }
            context.startService(intent)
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
            context.startService(intent)
        }
    }
}
