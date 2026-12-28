package com.example.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Login
import androidx.compose.material.icons.filled.AccessTime
import androidx.compose.material.icons.filled.Alarm
import androidx.compose.material.icons.filled.AlarmOff
import androidx.compose.material.icons.filled.BatterySaver
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Notifications
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.AppSettings
import com.example.domain.ClassSession
import com.example.domain.OngoingSessionPolicy
import com.example.domain.OperationMode
import com.example.domain.PersianTextUtils
import com.example.domain.ScheduledAlarmEntry
import com.example.domain.SchedulerSnapshot
import com.example.domain.ServerClock
import com.example.domain.SessionStatus
import com.example.domain.UserAttendanceStatus
import com.example.scheduler.WakeTestSnapshot
import com.example.scheduler.WakeTestStatus
import com.example.ui.theme.SuccessContainer
import com.example.ui.theme.SuccessGreen
import kotlinx.coroutines.delay

@Composable
fun ScheduleScreen(
    sessions: List<ClassSession>,
    settings: AppSettings,
    schedulerSnapshot: SchedulerSnapshot,
    hasActiveSession: Boolean,
    maskedUsername: String?,
    syncState: SyncBannerState,
    onLoginClick: () -> Unit,
    onWebViewLoginClick: () -> Unit,
    onRefreshClick: () -> Unit,
    onToggleOperationMode: () -> Unit,
    onRescheduleClick: () -> Unit,
    onRequestNotificationPermission: () -> Unit,
    onOpenExactAlarmSettings: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onOpenFullScreenIntentSettings: () -> Unit = {},
    onJoinSessionClick: (ClassSession) -> Unit,
    onOpenTestRoomClick: () -> Unit,
    wakeTestSnapshot: WakeTestSnapshot = WakeTestSnapshot(),
    onScheduleWakeUpTest: () -> Unit = {},
    onCancelWakeUpTest: () -> Unit = {},
    onToggleSessionAutoJoin: (ClassSession, Boolean) -> Unit = { _, _ -> },
    onViewLogsClick: () -> Unit = {},
    serverClock: ServerClock = ServerClock(),
    animationsEnabled: Boolean? = null
) {
    val resolvedAnimationsEnabled = animationsEnabled ?: rememberSystemAnimationsEnabled()
    var nowMillis by remember(serverClock) { mutableLongStateOf(serverClock.adjustedNowMillis()) }
    LaunchedEffect(serverClock) {
        while (true) {
            delay(15_000L)
            nowMillis = serverClock.adjustedNowMillis()
        }
    }

    val visibleSessions = remember(sessions, nowMillis) {
        OngoingSessionPolicy.filterVisibleSessions(sessions, nowMillis)
    }
    val liveSessions = remember(visibleSessions, nowMillis) {
        OngoingSessionPolicy.getLiveSessionsSorted(visibleSessions, nowMillis)
    }
    val upcomingSessions = remember(visibleSessions, liveSessions) {
        val liveIds = liveSessions.mapTo(HashSet()) { it.id }
        visibleSessions.filterNot { it.id in liveIds }
    }
    val nextClass = remember(visibleSessions) {
        visibleSessions.firstOrNull()
    }
    val hasMissingPermission = !schedulerSnapshot.notificationsGranted ||
        !schedulerSnapshot.exactAlarmGranted ||
        !schedulerSnapshot.batteryUnrestricted ||
        !schedulerSnapshot.fullScreenIntentGranted

    val hasActiveWakeTest = wakeTestSnapshot.status == WakeTestStatus.SCHEDULED ||
        wakeTestSnapshot.status == WakeTestStatus.FIRED
    var toolsExpanded by remember { mutableStateOf(hasActiveWakeTest) }
    LaunchedEffect(hasActiveWakeTest) {
        if (hasActiveWakeTest) toolsExpanded = true
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("schedule_screen_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            HeroNextStepCard(
                nowMillis = nowMillis,
                nextClass = nextClass,
                nextAlarm = nextClass?.let { schedulerSnapshot.entries[it.id] },
                autoJoinEnabled = settings.autoJoinEnabled,
                hasActiveSession = hasActiveSession,
                maskedUsername = maskedUsername,
                isSyncing = syncState is SyncBannerState.Syncing,
                onRefreshClick = onRefreshClick,
                onLoginClick = onLoginClick,
                onJoinNextClick = { nextClass?.let(onJoinSessionClick) }
            )
        }

        // Sync status / error banner
        item {
            AnimatedVisibility(visible = syncState !is SyncBannerState.Idle) {
                SyncStatusBanner(
                    state = syncState,
                    onWebViewLoginClick = onWebViewLoginClick,
                    onViewLogsClick = onViewLogsClick,
                    onRetryClick = onRefreshClick
                )
            }
        }

        // Before login: keep the home screen ultra-simple with just the single LMS login hero card
        if (!hasActiveSession) {
            item { Spacer(modifier = Modifier.height(8.dp)) }
            return@LazyColumn
        }

        // Dedicated top live-classes section (ALL live classes, sorted by earliest end time)
        if (liveSessions.isNotEmpty()) {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                        .testTag("live_sessions_section_header"),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LiveGreenLamp(
                        modifier = Modifier.testTag("live_section_green_lamp"),
                        animationsEnabled = resolvedAnimationsEnabled,
                        contentDescription = "کلاس زنده"
                    )
                    Text(
                        text = "در حال برگزاری",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = SuccessGreen
                    )
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = SuccessContainer
                    ) {
                        Text(
                            text = PersianTextUtils.toPersianDigits(liveSessions.size.toString()),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = SuccessGreen,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
            }
            items(liveSessions, key = { "live_${it.id}" }) { session ->
                ClassSessionCard(
                    session = session,
                    nowMillis = nowMillis,
                    alarmEntry = schedulerSnapshot.entries[session.id],
                    autoJoinEnabled = settings.autoJoinEnabled,
                    animationsEnabled = resolvedAnimationsEnabled,
                    onJoinClick = { onJoinSessionClick(session) },
                    onToggleAutoJoin = { enabled -> onToggleSessionAutoJoin(session, enabled) }
                )
            }
        }

        // Section header — shown immediately after live classes with zero clutter above the schedule
        item {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "کلاس‌ها",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onBackground
                    )
                    if (visibleSessions.isNotEmpty()) {
                        Surface(
                            shape = RoundedCornerShape(99.dp),
                            color = MaterialTheme.colorScheme.primaryContainer
                        ) {
                            Text(
                                text = PersianTextUtils.toPersianDigits(visibleSessions.size.toString()),
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    if (settings.lastSyncMillis > 0L) {
                        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                            Text(
                                text = PersianTextUtils.formatTehranTime(settings.lastSyncMillis),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (visibleSessions.isNotEmpty() && settings.autoJoinEnabled) {
                    TextButton(
                        onClick = onRescheduleClick,
                        modifier = Modifier.testTag("reschedule_alarms_button")
                    ) {
                        Icon(Icons.Filled.Alarm, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("تنظیم آلارم")
                    }
                }
            }
        }

        if (visibleSessions.isEmpty()) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(52.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primaryContainer),
                            contentAlignment = Alignment.Center
                        ) {
                            Icon(
                                imageVector = Icons.Filled.CalendarMonth,
                                contentDescription = "برنامه خالی",
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(26.dp)
                            )
                        }
                        Text(
                            text = "برنامه‌ای دریافت نشده",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                        Button(
                            onClick = onRefreshClick,
                            enabled = syncState !is SyncBannerState.Syncing,
                            modifier = Modifier.testTag("empty_refresh_button")
                        ) {
                            Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("دریافت برنامه")
                        }
                    }
                }
            }
        } else {
            items(upcomingSessions, key = { it.id }) { session ->
                ClassSessionCard(
                    session = session,
                    nowMillis = nowMillis,
                    alarmEntry = schedulerSnapshot.entries[session.id],
                    autoJoinEnabled = settings.autoJoinEnabled,
                    actionLabel = if (settings.operationMode == OperationMode.MANUAL_AUTO_CHAT) {
                        "ورود دستی"
                    } else {
                        "ورود"
                    },
                    onJoinClick = { onJoinSessionClick(session) },
                    onToggleAutoJoin = { enabled -> onToggleSessionAutoJoin(session, enabled) }
                )
            }
        }

        // Show missing permissions warning ONLY when logged in with actual scheduled classes in FULL_AUTO mode
        if (visibleSessions.isNotEmpty() && hasMissingPermission && settings.operationMode == OperationMode.FULL_AUTO) {
            item {
                MissingPermissionsCard(
                    snapshot = schedulerSnapshot,
                    onRequestNotifications = onRequestNotificationPermission,
                    onOpenExactAlarm = onOpenExactAlarmSettings,
                    onOpenBattery = onOpenBatterySettings,
                    onOpenFullScreenIntent = onOpenFullScreenIntentSettings
                )
            }
        }

        // Collapsible secondary tools & wake-up test keeps the home schedule clean and focused
        item {
            Surface(
                onClick = { toolsExpanded = !toolsExpanded },
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                tonalElevation = 1.dp,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .testTag("home_tools_toggle")
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Tune,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp)
                        )
                        Column {
                            Text(
                                text = "ابزارها و تست اتصال",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = if (settings.autoJoinEnabled) {
                                    "حالت: خودکار • تست جلسه و بیدار شدن"
                                } else {
                                    "حالت: دستی • تست جلسه و بیدار شدن"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(
                        imageVector = if (toolsExpanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore,
                        contentDescription = if (toolsExpanded) "بستن ابزارها" else "باز کردن ابزارها",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }

        item {
            AnimatedVisibility(visible = toolsExpanded) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        OutlinedButton(
                            onClick = onToggleOperationMode,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("home_mode_toggle_button")
                        ) {
                            Icon(
                                imageVector = if (settings.autoJoinEnabled) Icons.Filled.Alarm else Icons.Filled.AlarmOff,
                                contentDescription = null,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(if (settings.autoJoinEnabled) "حالت: خودکار" else "حالت: دستی")
                            Spacer(Modifier.width(4.dp))
                            Icon(
                                imageVector = Icons.Filled.SwapHoriz,
                                contentDescription = "تغییر حالت",
                                modifier = Modifier.size(16.dp)
                            )
                        }

                        OutlinedButton(
                            onClick = onOpenTestRoomClick,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 0.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag("open_real_testroom_button")
                        ) {
                            Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("جلسه تست LMS")
                        }
                    }

                    WakeUpTestCard(
                        snapshot = wakeTestSnapshot,
                        fullScreenIntentGranted = schedulerSnapshot.fullScreenIntentGranted,
                        exactAlarmGranted = schedulerSnapshot.exactAlarmGranted,
                        onOpenFullScreenIntent = onOpenFullScreenIntentSettings,
                        onOpenExactAlarm = onOpenExactAlarmSettings,
                        onSchedule = onScheduleWakeUpTest,
                        onCancel = onCancelWakeUpTest,
                        onViewLogs = onViewLogsClick
                    )
                }
            }
        }

        item { Spacer(modifier = Modifier.height(8.dp)) }
    }
}

@Composable
private fun HeroNextStepCard(
    nowMillis: Long,
    nextClass: ClassSession?,
    nextAlarm: ScheduledAlarmEntry?,
    autoJoinEnabled: Boolean,
    hasActiveSession: Boolean,
    maskedUsername: String?,
    isSyncing: Boolean,
    onRefreshClick: () -> Unit,
    onLoginClick: () -> Unit,
    onJoinNextClick: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primary),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(modifier = Modifier.fillMaxWidth()) {
            Image(
                painter = painterResource(id = R.drawable.hero_isfahan_campus_1798233161050),
                contentDescription = "دانشگاه اصفهان",
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
                alpha = 0.22f
            )
            Box(
                modifier = Modifier
                    .matchParentSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.76f),
                                MaterialTheme.colorScheme.primary.copy(alpha = 0.95f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Surface(
                            shape = CircleShape,
                            color = Color.White,
                            border = BorderStroke(
                                1.5.dp,
                                MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.6f)
                            ),
                            shadowElevation = 2.dp,
                            modifier = Modifier
                                .size(44.dp)
                                .testTag("nimkat_header_logo")
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_nimkat_foreground),
                                contentDescription = "لوگوی نیمکت",
                                contentScale = ContentScale.Fit,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(2.dp)
                                    .clip(CircleShape)
                            )
                        }
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(
                                text = "نیمکت",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                            // Clean RTL date + explicit LTR clock pill so bidi never scrambles
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = PersianTextUtils.formatTehranJalaliDate(nowMillis),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                                )
                                Surface(
                                    shape = RoundedCornerShape(99.dp),
                                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.18f)
                                ) {
                                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                                        Text(
                                            text = PersianTextUtils.formatTehranTime(nowMillis),
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = MaterialTheme.colorScheme.onPrimary,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }

                    if (hasActiveSession) {
                        FilledTonalButton(
                            onClick = onRefreshClick,
                            enabled = !isSyncing,
                            colors = ButtonDefaults.filledTonalButtonColors(
                                containerColor = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.2f),
                                contentColor = MaterialTheme.colorScheme.onPrimary
                            ),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                            modifier = Modifier.testTag("refresh_schedule_button")
                        ) {
                            if (isSyncing) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(16.dp),
                                    strokeWidth = 2.dp,
                                    color = MaterialTheme.colorScheme.onPrimary
                                )
                            } else {
                                Icon(
                                    imageVector = Icons.Filled.Refresh,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                            Spacer(Modifier.width(4.dp))
                            Text("تازه‌سازی")
                        }
                    }
                }

                // Single unmistakable next-step card inside Hero
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.15f),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Icon(
                            imageVector = when {
                                !hasActiveSession -> Icons.Filled.Lock
                                nextClass != null -> Icons.Filled.AccessTime
                                else -> Icons.Filled.CheckCircle
                            },
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onPrimary,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            when {
                                !hasActiveSession -> {
                                    Text(
                                        text = "قدم بعدی: ورود به حساب",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                }
                                nextClass != null -> {
                                    Text(
                                        text = nextClass.title,
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimary,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val delta = nextClass.startTimeMillis - nowMillis
                                    val statusText = if (OngoingSessionPolicy.isLiveNow(nextClass, nowMillis)) {
                                        "در حال برگزاری"
                                    } else {
                                        "تا شروع ${PersianTextUtils.formatDurationRemaining(delta)}"
                                    }
                                    val alarmPart = when {
                                        !autoJoinEnabled -> ""
                                        !nextClass.autoJoinEnabled -> " • ورود خودکار خاموش"
                                        nextAlarm != null -> " • آلارم ${PersianTextUtils.formatTehranTime(nextAlarm.triggerAtMillis)}"
                                        else -> ""
                                    }
                                    Text(
                                        text = "$statusText$alarmPart",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.9f)
                                    )
                                }
                                else -> {
                                    Text(
                                        text = maskedUsername ?: "حساب متصل",
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onPrimary
                                    )
                                    Text(
                                        text = "قدم بعدی: دریافت برنامه",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.88f)
                                    )
                                }
                            }
                        }

                        if (!hasActiveSession) {
                            FilledTonalButton(
                                onClick = onLoginClick,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.onPrimary,
                                    contentColor = MaterialTheme.colorScheme.primary
                                ),
                                modifier = Modifier.testTag("hero_login_button")
                            ) {
                                Icon(
                                    Icons.AutoMirrored.Filled.Login,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(Modifier.width(4.dp))
                                Text("ورود به LMS")
                            }
                        } else if (nextClass != null) {
                            val isNextLive = OngoingSessionPolicy.isLiveNow(nextClass, nowMillis)
                            FilledTonalButton(
                                onClick = onJoinNextClick,
                                colors = ButtonDefaults.filledTonalButtonColors(
                                    containerColor = MaterialTheme.colorScheme.onPrimary,
                                    contentColor = MaterialTheme.colorScheme.primary
                                ),
                                modifier = Modifier.testTag("hero_join_next_button")
                            ) {
                                Text(if (isNextLive) "ورود فوری" else "ورود")
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MissingPermissionsCard(
    snapshot: SchedulerSnapshot,
    onRequestNotifications: () -> Unit,
    onOpenExactAlarm: () -> Unit,
    onOpenBattery: () -> Unit,
    onOpenFullScreenIntent: () -> Unit
) {
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("missing_permissions_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Filled.WarningAmber,
                    contentDescription = "مجوزهای لازم",
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = "مجوزهای لازم برای ورود خودکار",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            if (!snapshot.fullScreenIntentGranted) {
                Text(
                    text = "برای باز شدن خودکار صفحه جلسه روی صفحه قفل بدون لمس اعلان، «نمایش تمام‌صفحه روی قفل» را فعال کنید.",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSecondaryContainer
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (!snapshot.exactAlarmGranted) {
                    Button(
                        onClick = onOpenExactAlarm,
                        modifier = Modifier.testTag("grant_exact_alarm_button")
                    ) {
                        Icon(Icons.Filled.Alarm, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("آلارم دقیق")
                    }
                }
                if (!snapshot.fullScreenIntentGranted) {
                    Button(
                        onClick = onOpenFullScreenIntent,
                        modifier = Modifier.testTag("grant_full_screen_intent_button")
                    ) {
                        Icon(Icons.Filled.Lock, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("نمایش تمام‌صفحه")
                    }
                }
                if (!snapshot.notificationsGranted) {
                    FilledTonalButton(
                        onClick = onRequestNotifications,
                        modifier = Modifier.testTag("grant_notifications_button")
                    ) {
                        Icon(Icons.Filled.Notifications, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("اعلان‌ها")
                    }
                }
                if (!snapshot.batteryUnrestricted) {
                    OutlinedButton(
                        onClick = onOpenBattery,
                        modifier = Modifier.testTag("open_battery_settings_button")
                    ) {
                        Icon(Icons.Filled.BatterySaver, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("باتری")
                    }
                }
            }
        }
    }
}

@Composable
internal fun SyncStatusBanner(
    state: SyncBannerState,
    onWebViewLoginClick: () -> Unit,
    onViewLogsClick: () -> Unit,
    onRetryClick: () -> Unit
) {
    val bg: Color
    val fg: Color
    val icon: androidx.compose.ui.graphics.vector.ImageVector
    var stepLabel: String? = null
    val message: String
    var showActions = false
    var showViewReport = false
    var showInteractiveLogin = false

    when (state) {
        is SyncBannerState.Idle -> return
        is SyncBannerState.Syncing -> {
            bg = MaterialTheme.colorScheme.primaryContainer
            fg = MaterialTheme.colorScheme.onPrimaryContainer
            icon = Icons.Filled.Refresh
            message = state.messageFa
        }
        is SyncBannerState.Success -> {
            bg = SuccessContainer
            fg = SuccessGreen
            icon = Icons.Filled.CheckCircle
            message = state.messageFa
        }
        is SyncBannerState.Error -> {
            bg = MaterialTheme.colorScheme.errorContainer
            fg = MaterialTheme.colorScheme.onErrorContainer
            icon = Icons.Filled.ErrorOutline
            stepLabel = state.stepFa
            message = state.messageFa
            showActions = true
            showViewReport = state.suggestViewReport
            showInteractiveLogin = state.suggestInteractiveLogin
        }
    }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = bg,
        modifier = Modifier
            .fillMaxWidth()
            .testTag("sync_status_banner")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(icon, contentDescription = null, tint = fg, modifier = Modifier.size(18.dp))
                Column(modifier = Modifier.weight(1f)) {
                    if (!stepLabel.isNullOrBlank()) {
                        Text(
                            text = stepLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = fg
                        )
                    }
                    Text(
                        text = message,
                        style = MaterialTheme.typography.bodySmall,
                        color = fg
                    )
                }
            }
            if (showActions) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (showViewReport) {
                        Button(
                            onClick = onViewLogsClick,
                            modifier = Modifier.testTag("banner_view_report_button")
                        ) {
                            Text("مشاهده گزارش")
                        }
                    } else if (showInteractiveLogin) {
                        Button(
                            onClick = onWebViewLoginClick,
                            modifier = Modifier.testTag("banner_webview_login_button")
                        ) {
                            Text("ورود از صفحه LMS")
                        }
                    }
                    OutlinedButton(
                        onClick = onRetryClick,
                        modifier = Modifier.testTag("banner_retry_button")
                    ) {
                        Text("تلاش مجدد")
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClassSessionCard(
    session: ClassSession,
    nowMillis: Long,
    onJoinClick: () -> Unit,
    alarmEntry: ScheduledAlarmEntry? = null,
    autoJoinEnabled: Boolean = true,
    actionLabel: String = "ورود",
    animationsEnabled: Boolean? = null,
    onToggleAutoJoin: (Boolean) -> Unit = {}
) {
    val resolvedAnimationsEnabled = animationsEnabled ?: rememberSystemAnimationsEnabled()
    val isLiveNow = OngoingSessionPolicy.isLiveNow(session, nowMillis)
    val isPast = OngoingSessionPolicy.isEnded(session, nowMillis)
    val liveProgress = if (isLiveNow) {
        OngoingSessionPolicy.computeLiveProgress(session, nowMillis)
    } else {
        null
    }
    val resolvedActionLabel = if (isLiveNow) {
        liveJoinButtonLabel(session.userStatus)
    } else {
        actionLabel
    }
    val effectiveEnd = OngoingSessionPolicy.effectiveEndTimeMillis(session)
    val timeRangeText = if (session.startTimeMillis > 0L && session.endTimeMillis > 0L) {
        "${PersianTextUtils.formatTehranTime(session.startTimeMillis)} تا ${PersianTextUtils.formatTehranTime(session.endTimeMillis)}"
    } else if (session.startTimeMillis > 0L) {
        "ساعت ${PersianTextUtils.formatTehranTime(session.startTimeMillis)} • پایان نامشخص"
    } else {
        "زمان نامشخص"
    }
    val liveEndText = if (session.endTimeMillis > 0L) {
        "پایان: ${PersianTextUtils.formatTehranTime(session.endTimeMillis)}"
    } else if (effectiveEnd > 0L) {
        "پایان تقریبی: ${PersianTextUtils.formatTehranTime(effectiveEnd)}"
    } else {
        "پایان نامشخص"
    }
    val dateLabel = session.sourceDateLabel.ifBlank {
        if (session.startTimeMillis > 0L) PersianTextUtils.formatTehranJalaliDate(session.startTimeMillis) else ""
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (isLiveNow) {
                SuccessContainer.copy(alpha = 0.24f)
            } else {
                MaterialTheme.colorScheme.surface
            }
        ),
        border = if (isLiveNow) BorderStroke(1.dp, SuccessGreen.copy(alpha = 0.42f)) else null,
        elevation = CardDefaults.cardElevation(defaultElevation = if (isLiveNow) 2.dp else 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("class_session_card_${session.id}")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (isLiveNow) {
                        Modifier
                            .liveAccentBar(color = SuccessGreen, width = 4.dp)
                            .padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 10.dp)
                    } else {
                        Modifier.padding(14.dp)
                    }
                ),
            verticalArrangement = Arrangement.spacedBy(if (isLiveNow) 8.dp else 10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        if (isLiveNow) {
                            LiveGreenLamp(
                                modifier = Modifier.testTag("live_lamp_${session.id}"),
                                animationsEnabled = resolvedAnimationsEnabled,
                                contentDescription = "لامپ سبز در حال برگزاری"
                            )
                        }
                        Text(
                            text = session.title,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                    Text(
                        text = if (dateLabel.isNotBlank()) "$dateLabel • $timeRangeText" else timeRangeText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (isLiveNow) {
                        Text(
                            text = liveEndText,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = SuccessGreen,
                            modifier = Modifier.testTag("live_end_time_${session.id}")
                        )
                    }
                }
                Spacer(Modifier.width(8.dp))
                Column(
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    StatusBadge(
                        label = when {
                            isLiveNow -> "در حال برگزاری"
                            isPast -> "پایان یافته"
                            else -> session.status.labelFa
                        },
                        isHighlighted = isLiveNow || session.status == SessionStatus.ACTIVE_LISTENING,
                        isAmber = false,
                        showLiveLamp = isLiveNow
                    )
                    val localBadgeText = when {
                        isLiveNow && session.userStatus != UserAttendanceStatus.IDLE -> "حضور: ${session.userStatus.labelFa}"
                        isLiveNow && session.status != SessionStatus.SCHEDULED -> "محلی: ${session.status.labelFa}"
                        else -> null
                    }
                    if (localBadgeText != null) {
                        Text(
                            text = localBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.testTag("local_status_${session.id}")
                        )
                    }
                }
            }

            // Elapsed progress bar + remaining time computed from ServerClock (hidden if start/end invalid)
            if (isLiveNow && liveProgress != null) {
                LiveProgressSection(
                    sessionId = session.id,
                    progress = liveProgress
                )
            }

            // Small status / supplementary / sent-message badges
            if (session.isSupplementary || session.greetingSent || session.closingSent) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (session.isSupplementary) {
                        TinyInfoBadge(
                            label = "تکمیلی",
                            containerColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.testTag("supplementary_badge_${session.id}")
                        )
                    }
                    if (session.greetingSent) {
                        TinyInfoBadge(
                            label = "سلام ارسال شد",
                            containerColor = SuccessContainer,
                            contentColor = SuccessGreen,
                            icon = Icons.Filled.Check,
                            modifier = Modifier.testTag("greeting_sent_badge_${session.id}")
                        )
                    }
                    if (session.closingSent) {
                        TinyInfoBadge(
                            label = "خسته نباشید",
                            containerColor = SuccessContainer,
                            contentColor = SuccessGreen,
                            icon = Icons.Filled.Check,
                            modifier = Modifier.testTag("closing_sent_badge_${session.id}")
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val (chipBg, chipFg, chipText, chipIcon) = when {
                        isPast -> Quad(
                            MaterialTheme.colorScheme.surfaceVariant,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            "گذشته",
                            Icons.Filled.AlarmOff
                        )
                        !autoJoinEnabled -> Quad(
                            MaterialTheme.colorScheme.surfaceVariant,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            "دستی",
                            Icons.Filled.AlarmOff
                        )
                        !session.autoJoinEnabled -> Quad(
                            MaterialTheme.colorScheme.surfaceVariant,
                            MaterialTheme.colorScheme.onSurfaceVariant,
                            "غیرفعال",
                            Icons.Filled.AlarmOff
                        )
                        alarmEntry != null && alarmEntry.isExact -> Quad(
                            SuccessContainer,
                            SuccessGreen,
                            "آلارم ${PersianTextUtils.formatTehranTime(alarmEntry.triggerAtMillis)}",
                            Icons.Filled.Alarm
                        )
                        alarmEntry != null -> Quad(
                            MaterialTheme.colorScheme.secondaryContainer,
                            MaterialTheme.colorScheme.onSecondaryContainer,
                            "تقریبی ${PersianTextUtils.formatTehranTime(alarmEntry.triggerAtMillis)}",
                            Icons.Filled.WarningAmber
                        )
                        isLiveNow -> Quad(
                            SuccessContainer,
                            SuccessGreen,
                            "آماده ورود",
                            Icons.Filled.CheckCircle
                        )
                        else -> Quad(
                            MaterialTheme.colorScheme.secondaryContainer,
                            MaterialTheme.colorScheme.onSecondaryContainer,
                            "بدون آلارم",
                            Icons.Filled.AlarmOff
                        )
                    }
                    Surface(shape = RoundedCornerShape(8.dp), color = chipBg) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(chipIcon, contentDescription = null, tint = chipFg, modifier = Modifier.size(14.dp))
                            Text(
                                text = chipText,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Medium,
                                color = chipFg
                            )
                        }
                    }
                }

                Spacer(Modifier.width(8.dp))
                if (isLiveNow) {
                    Button(
                        onClick = onJoinClick,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SuccessGreen,
                            contentColor = Color.White
                        ),
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("join_session_button_${session.id}")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(resolvedActionLabel)
                    }
                } else {
                    FilledTonalButton(
                        onClick = onJoinClick,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag("join_session_button_${session.id}")
                    ) {
                        Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(resolvedActionLabel)
                    }
                }
            }

            if (!isPast) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .clickable(enabled = autoJoinEnabled) {
                            onToggleAutoJoin(!session.autoJoinEnabled)
                        },
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Checkbox(
                        checked = autoJoinEnabled && session.autoJoinEnabled,
                        enabled = autoJoinEnabled,
                        onCheckedChange = { checked -> onToggleAutoJoin(checked) },
                        modifier = Modifier.testTag("auto_join_checkbox_${session.id}")
                    )
                    Text(
                        text = when {
                            !autoJoinEnabled -> "ورود خودکار (در تنظیمات خاموش است — فقط دستی)"
                            !session.autoJoinEnabled -> "ورود خودکار برای این کلاس خاموش است"
                            isLiveNow -> "ورود خودکار فعال • آماده ورود"
                            else -> "ورود خودکار فعال"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = if (autoJoinEnabled && session.autoJoinEnabled) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                }
            }
        }
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

@Composable
private fun StatusBadge(
    label: String,
    isHighlighted: Boolean,
    isAmber: Boolean,
    showLiveLamp: Boolean = false
) {
    val bg = when {
        isAmber -> MaterialTheme.colorScheme.secondaryContainer
        isHighlighted -> SuccessContainer
        else -> MaterialTheme.colorScheme.primaryContainer
    }
    val fg = when {
        isAmber -> MaterialTheme.colorScheme.onSecondaryContainer
        isHighlighted -> SuccessGreen
        else -> MaterialTheme.colorScheme.onPrimaryContainer
    }
    Surface(
        shape = RoundedCornerShape(99.dp),
        color = bg
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            if (showLiveLamp) {
                Box(
                    modifier = Modifier
                        .size(6.dp)
                        .clip(CircleShape)
                        .background(SuccessGreen)
                )
            }
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = fg
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun WakeUpTestCard(
    snapshot: WakeTestSnapshot,
    fullScreenIntentGranted: Boolean,
    exactAlarmGranted: Boolean,
    onOpenFullScreenIntent: () -> Unit,
    onOpenExactAlarm: () -> Unit,
    onSchedule: () -> Unit,
    onCancel: () -> Unit,
    onViewLogs: () -> Unit
) {
    var tickNow by remember(snapshot.status, snapshot.triggerAtMillis) {
        mutableLongStateOf(System.currentTimeMillis())
    }
    LaunchedEffect(snapshot.status, snapshot.triggerAtMillis) {
        if (snapshot.status == WakeTestStatus.SCHEDULED) {
            while (true) {
                delay(1_000L)
                tickNow = System.currentTimeMillis()
            }
        }
    }

    val containerColor = when (snapshot.status) {
        WakeTestStatus.SUCCEEDED -> SuccessContainer
        WakeTestStatus.FAILED -> MaterialTheme.colorScheme.errorContainer
        WakeTestStatus.SCHEDULED, WakeTestStatus.FIRED -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.65f)
        else -> MaterialTheme.colorScheme.surface
    }
    val contentColor = when (snapshot.status) {
        WakeTestStatus.SUCCEEDED -> SuccessGreen
        WakeTestStatus.FAILED -> MaterialTheme.colorScheme.onErrorContainer
        WakeTestStatus.SCHEDULED, WakeTestStatus.FIRED -> MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.onSurface
    }
    val statusBadgeText = when (snapshot.status) {
        WakeTestStatus.IDLE -> "آماده"
        WakeTestStatus.SCHEDULED -> if (snapshot.isExact) "زمان‌بندی دقیق" else "زمان‌بندی تقریبی"
        WakeTestStatus.FIRED -> "در حال اجرا"
        WakeTestStatus.SUCCEEDED -> "موفق"
        WakeTestStatus.FAILED -> "ناموفق"
        WakeTestStatus.CANCELLED -> "لغو شد"
    }

    Card(
        shape = RoundedCornerShape(18.dp),
        colors = CardDefaults.cardColors(containerColor = containerColor),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("wake_up_test_card")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = when (snapshot.status) {
                            WakeTestStatus.SUCCEEDED -> Icons.Filled.CheckCircle
                            WakeTestStatus.FAILED -> Icons.Filled.ErrorOutline
                            WakeTestStatus.CANCELLED -> Icons.Filled.AlarmOff
                            else -> Icons.Filled.Alarm
                        },
                        contentDescription = null,
                        tint = if (snapshot.status == WakeTestStatus.IDLE) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            contentColor
                        },
                        modifier = Modifier.size(20.dp)
                    )
                    Text(
                        text = "تست بیدار شدن",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = contentColor
                    )
                }
                if (snapshot.status != WakeTestStatus.IDLE) {
                    Surface(
                        shape = RoundedCornerShape(99.dp),
                        color = contentColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = statusBadgeText,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = contentColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                        )
                    }
                }
            }

            if (snapshot.status == WakeTestStatus.SCHEDULED && snapshot.triggerAtMillis > 0L) {
                val remainingMs = (snapshot.triggerAtMillis - tickNow).coerceAtLeast(0L)
                val totalSec = (remainingMs / 1000L).toInt()
                val min = totalSec / 60
                val sec = totalSec % 60
                val countdownFa = PersianTextUtils.toPersianDigits(
                    String.format(java.util.Locale.US, "%02d:%02d", min, sec)
                )
                val targetTimeFa = PersianTextUtils.formatTehranTime(snapshot.triggerAtMillis)
                Text(
                    text = if (remainingMs > 0L) {
                        "اجرا در ساعت $targetTimeFa • باقی‌مانده: $countdownFa"
                    } else {
                        "زمان اجرا فرا رسیده؛ منتظر فعال شدن آلارم..."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = contentColor,
                    modifier = Modifier.testTag("wake_test_countdown_text")
                )
                if (!snapshot.isExact) {
                    Text(
                        text = "هشدار: مجوز آلارم دقیق فعال نیست و زمان اجرا ممکن است تقریبی باشد.",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            } else {
                Text(
                    text = snapshot.detailFa.ifBlank {
                        "۲ دقیقه دیگر با همان مسیر آلارم دقیق کلاس‌ها گوشی بیدار می‌شود، وارد جلسه تست LMS می‌شود، صوت تنها شنونده وصل می‌شود، جزئیات جلسه بسته می‌شود و سلام ارسال می‌شود."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = if (snapshot.status == WakeTestStatus.IDLE || snapshot.status == WakeTestStatus.CANCELLED) {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    } else {
                        contentColor
                    }
                )
            }

            if (!fullScreenIntentGranted || !exactAlarmGranted) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = buildString {
                                append("برای بیدار شدن و باز شدن خودکار روی قفل گوشی بدون لمس نوتیف، ")
                                if (!fullScreenIntentGranted && !exactAlarmGranted) {
                                    append("«آلارم دقیق» و «نمایش تمام‌صفحه روی قفل»")
                                } else if (!fullScreenIntentGranted) {
                                    append("«نمایش تمام‌صفحه روی قفل»")
                                } else {
                                    append("«آلارم دقیق»")
                                }
                                append(" را فعال کنید.")
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            if (!fullScreenIntentGranted) {
                                OutlinedButton(
                                    onClick = onOpenFullScreenIntent,
                                    modifier = Modifier.testTag("wake_test_enable_fullscreen_button")
                                ) {
                                    Text("فعال‌سازی نمایش تمام‌صفحه")
                                }
                            }
                            if (!exactAlarmGranted) {
                                OutlinedButton(
                                    onClick = onOpenExactAlarm,
                                    modifier = Modifier.testTag("wake_test_enable_exact_alarm_button")
                                ) {
                                    Text("فعال‌سازی آلارم دقیق")
                                }
                            }
                        }
                    }
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                if (snapshot.status == WakeTestStatus.SCHEDULED) {
                    OutlinedButton(
                        onClick = onCancel,
                        modifier = Modifier.testTag("cancel_wake_test_button")
                    ) {
                        Icon(Icons.Filled.AlarmOff, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("لغو تست")
                    }
                } else {
                    FilledTonalButton(
                        onClick = onSchedule,
                        modifier = Modifier.testTag("schedule_wake_test_button")
                    ) {
                        Icon(Icons.Filled.Alarm, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(
                            when (snapshot.status) {
                                WakeTestStatus.FAILED -> "تلاش مجدد تست"
                                WakeTestStatus.SUCCEEDED -> "تست دوباره"
                                else -> "تست بیدار شدن"
                            }
                        )
                    }
                }

                if (snapshot.status != WakeTestStatus.IDLE) {
                    TextButton(
                        onClick = onViewLogs,
                        modifier = Modifier.testTag("wake_test_view_logs_button")
                    ) {
                        Text("مشاهده گزارش")
                    }
                }
            }
        }
    }
}
