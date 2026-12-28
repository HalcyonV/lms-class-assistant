package com.example

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.net.toUri
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.AppTab
import com.example.domain.OperationMode
import com.example.domain.ReadinessItemId
import com.example.domain.ReadinessStatus
import com.example.service.ClassAssistantService
import com.example.ui.AppUpdateBanner
import com.example.ui.LmsLoginDialog
import com.example.ui.LogsScreen
import com.example.ui.MainViewModel
import com.example.ui.ScheduleScreen
import com.example.ui.SettingsScreen
import com.example.ui.WebViewLoginDialog
import com.example.ui.theme.UiLmsAssistantTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    val notificationLauncher = rememberLauncherForActivityResult(
                        contract = ActivityResultContracts.RequestPermission(),
                        onResult = {
                            viewModel.refreshPermissionAndAlarmSnapshot()
                        }
                    )

                    LmsAssistantRoot(
                        viewModel = viewModel,
                        onRequestNotificationPermission = {
                            launchPostNotificationsIfNeeded(notificationLauncher::launch)
                        }
                    )
                }
            }
        }
    }

    @SuppressLint("ObsoleteSdkInt")
    private fun launchPostNotificationsIfNeeded(launch: (String) -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

private fun buildAppNotificationSettingsIntent(context: Context): Intent {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
        }
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = "package:${context.packageName}".toUri()
        }
    }
}

@Composable
private fun LmsAssistantRoot(
    viewModel: MainViewModel,
    onRequestNotificationPermission: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var selectedTab by rememberSaveable { mutableStateOf(AppTab.SCHEDULE) }

    // Immediately re-check permissions & reschedule exact alarms whenever user returns from Settings
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshPermissionAndAlarmSnapshot()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openExactAlarmSettings: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = "package:${context.packageName}".toUri()
            }
            runCatching { context.startActivity(intent) }
        }
    }
    val openBatterySettings: () -> Unit = {
        val intent = Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
        runCatching { context.startActivity(intent) }
    }
    val openFullScreenIntentSettings: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                data = "package:${context.packageName}".toUri()
            }
            val opened = runCatching { context.startActivity(intent) }.isSuccess
            if (!opened) {
                runCatching { context.startActivity(buildAppNotificationSettingsIntent(context)) }
            }
        } else {
            runCatching { context.startActivity(buildAppNotificationSettingsIntent(context)) }
        }
    }

    val openNotificationSettings: () -> Unit = {
        val opened = runCatching { context.startActivity(buildAppNotificationSettingsIntent(context)) }.isSuccess
        if (!opened) {
            onRequestNotificationPermission()
        }
    }

    val liveSessions by viewModel.liveSessions.collectAsStateWithLifecycle()
    val logs by viewModel.activityLogs.collectAsStateWithLifecycle()
    val diagnosticText by viewModel.latestDiagnosticText.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val schedulerSnapshot by viewModel.schedulerSnapshot.collectAsStateWithLifecycle()
    val wakeTestSnapshot by viewModel.wakeTestSnapshot.collectAsStateWithLifecycle()
    val bedtimeReadiness by viewModel.bedtimeReadiness.collectAsStateWithLifecycle()
    val hasCredentials by viewModel.hasCredentials.collectAsStateWithLifecycle()
    val hasActiveSession by viewModel.hasActiveSession.collectAsStateWithLifecycle()
    val maskedUsername by viewModel.maskedUsername.collectAsStateWithLifecycle()
    val displayUserName by viewModel.displayUserName.collectAsStateWithLifecycle()
    val syncState by viewModel.syncState.collectAsStateWithLifecycle()
    val showLoginDialog by viewModel.showLoginDialog.collectAsStateWithLifecycle()
    val showWebViewLogin by viewModel.showWebViewLogin.collectAsStateWithLifecycle()
    val updateBannerState by viewModel.updateBannerState.collectAsStateWithLifecycle()
    val activeServiceState by ClassAssistantService.activeState.collectAsStateWithLifecycle()

    if (showLoginDialog) {
        LmsLoginDialog(
            onDismiss = viewModel::dismissLoginDialog,
            onSubmit = viewModel::saveCredentialsAndSync,
            onOpenWebViewLogin = viewModel::openWebViewLogin
        )
    }

    if (showWebViewLogin) {
        WebViewLoginDialog(
            onDismiss = viewModel::dismissWebViewLogin,
            onCalendarHtmlCaptured = viewModel::parseCapturedWebViewCalendar,
            onOpenSessionUrl = { sessionUrl ->
                viewModel.dismissWebViewLogin()
                val title = if (sessionUrl.contains("/jaam/testroom", ignoreCase = true)) {
                    "جلسه تست برگزاری LMS"
                } else {
                    "کلاس آنلاین LMS"
                }
                viewModel.launchLiveSessionNow(
                    com.example.domain.ClassSession(
                        id = "manual_${sessionUrl.hashCode().toUInt()}",
                        title = title,
                        startTimeMillis = System.currentTimeMillis(),
                        endTimeMillis = 0L,
                        joinUrl = sessionUrl
                    )
                )
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.navigationBars,
            bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        AppTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationBarItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = tabIcon(tab, selected),
                                        contentDescription = tab.labelFa
                                    )
                                },
                                label = { Text(tab.labelFa) },
                                modifier = Modifier.testTag("nav_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        modifier = Modifier
                            .fillMaxHeight()
                            .statusBarsPadding(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        AppTab.entries.forEach { tab ->
                            val selected = selectedTab == tab
                            NavigationRailItem(
                                selected = selected,
                                onClick = { selectedTab = tab },
                                icon = {
                                    Icon(
                                        imageVector = tabIcon(tab, selected),
                                        contentDescription = tab.labelFa
                                    )
                                },
                                label = { Text(tab.labelFa) },
                                modifier = Modifier.testTag("nav_rail_${tab.name.lowercase()}")
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .statusBarsPadding(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .widthIn(max = 720.dp)
                    ) {
                        AppUpdateBanner(
                            state = updateBannerState,
                            onDownloadClick = { url ->
                                runCatching {
                                    context.startActivity(viewModel.createDownloadIntent(url))
                                }
                            },
                            onDismissClick = viewModel::dismissUpdateBanner
                        )

                        if (activeServiceState.isRunning) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = activeServiceState.classTitle,
                                            style = MaterialTheme.typography.titleSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                        Text(
                                            text = activeServiceState.statusText,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer
                                        )
                                    }
                                    TextButton(
                                        onClick = viewModel::stopActiveService,
                                        modifier = Modifier.testTag("mini_bar_stop_service")
                                    ) {
                                        Icon(
                                            Icons.Filled.Stop,
                                            contentDescription = "توقف سرویس",
                                            modifier = Modifier.size(18.dp),
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                        Text(
                                            "توقف",
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                            when (selectedTab) {
                                AppTab.SCHEDULE -> ScheduleScreen(
                                    sessions = liveSessions,
                                    settings = settings,
                                    schedulerSnapshot = schedulerSnapshot,
                                    hasActiveSession = hasActiveSession,
                                    maskedUsername = displayUserName,
                                    syncState = syncState,
                                    onLoginClick = viewModel::openLoginDialog,
                                    onWebViewLoginClick = viewModel::openWebViewLogin,
                                    onRefreshClick = { viewModel.refreshSchedule() },
                                    onToggleOperationMode = {
                                        val nextMode = if (settings.operationMode == OperationMode.FULL_AUTO) {
                                            OperationMode.MANUAL_AUTO_CHAT
                                        } else {
                                            OperationMode.FULL_AUTO
                                        }
                                        viewModel.setOperationMode(nextMode)
                                    },
                                    onRescheduleClick = viewModel::rescheduleNow,
                                    onRequestNotificationPermission = onRequestNotificationPermission,
                                    onOpenExactAlarmSettings = openExactAlarmSettings,
                                    onOpenBatterySettings = openBatterySettings,
                                    onOpenFullScreenIntentSettings = openFullScreenIntentSettings,
                                    onJoinSessionClick = viewModel::launchLiveSessionNow,
                                    onOpenTestRoomClick = viewModel::launchRealTestRoom,
                                    wakeTestSnapshot = wakeTestSnapshot,
                                    onScheduleWakeUpTest = viewModel::scheduleWakeUpTest,
                                    onCancelWakeUpTest = viewModel::cancelWakeUpTest,
                                    onToggleSessionAutoJoin = viewModel::toggleSessionAutoJoin,
                                    onViewLogsClick = { selectedTab = AppTab.LOGS },
                                    serverClock = viewModel.serverClock
                                )

                                AppTab.LOGS -> LogsScreen(
                                    logs = logs,
                                    diagnosticText = diagnosticText,
                                    onClearLogs = viewModel::clearLogs
                                )

                                AppTab.SETTINGS -> SettingsScreen(
                                    settings = settings,
                                    schedulerSnapshot = schedulerSnapshot,
                                    hasCredentials = hasCredentials,
                                    hasActiveSession = hasActiveSession,
                                    maskedUsername = displayUserName ?: maskedUsername,
                                    onOperationModeChange = viewModel::setOperationMode,
                                    onGreetingChange = viewModel::setGreetingEnabled,
                                    onJoinAudioChange = viewModel::setJoinAudioEnabled,
                                    onOpenLogin = viewModel::openLoginDialog,
                                    onOpenWebViewLogin = viewModel::openWebViewLogin,
                                    onLogoutClearAll = viewModel::logoutAndClearAllData,
                                    onSaveQuickComments = viewModel::saveQuickComments,
                                    onResetQuickComments = viewModel::resetQuickComments,
                                    onRequestNotificationPermission = onRequestNotificationPermission,
                                    onOpenExactAlarmSettings = openExactAlarmSettings,
                                    onOpenBatterySettings = openBatterySettings,
                                    onOpenFullScreenIntentSettings = openFullScreenIntentSettings,
                                    bedtimeReadiness = bedtimeReadiness,
                                    onReadinessItemClick = { itemId ->
                                        when (itemId) {
                                            ReadinessItemId.LMS_LOGIN -> {
                                                val loginItem = bedtimeReadiness.items.firstOrNull { it.id == ReadinessItemId.LMS_LOGIN }
                                                if (!hasCredentials || loginItem?.status == ReadinessStatus.MISSING) {
                                                    viewModel.openLoginDialog()
                                                } else {
                                                    selectedTab = AppTab.SCHEDULE
                                                    viewModel.refreshSchedule()
                                                }
                                            }
                                            ReadinessItemId.EXACT_ALARM -> openExactAlarmSettings()
                                            ReadinessItemId.FULL_SCREEN_INTENT -> openFullScreenIntentSettings()
                                            ReadinessItemId.BATTERY_UNRESTRICTED -> openBatterySettings()
                                            ReadinessItemId.NOTIFICATIONS -> {
                                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                                    !schedulerSnapshot.notificationsGranted
                                                ) {
                                                    onRequestNotificationPermission()
                                                } else {
                                                    openNotificationSettings()
                                                }
                                            }
                                        }
                                    },
                                    onConfirmBeforeQuickCommentChange = viewModel::setConfirmBeforeQuickComment,
                                    onGreetingModeChange = viewModel::setGreetingMode,
                                    onGreetingMessageSave = viewModel::setGreetingMessageText,
                                    onGreetingAutoWindowChange = viewModel::setGreetingAutoWindowMinutes,
                                    onGreetingLateModeChange = viewModel::setGreetingLateMode,
                                    onGreetingResetDefaults = viewModel::resetGreetingSettings,
                                    onFarewellModeChange = viewModel::setFarewellMode,
                                    onFarewellSettingsSave = viewModel::setFarewellSettings,
                                    onFarewellResetDefaults = viewModel::resetFarewellSettings
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun tabIcon(tab: AppTab, selected: Boolean) = when (tab) {
    AppTab.SCHEDULE -> if (selected) Icons.Filled.CalendarMonth else Icons.Outlined.CalendarMonth
    AppTab.LOGS -> if (selected) Icons.Filled.History else Icons.Outlined.History
    AppTab.SETTINGS -> if (selected) Icons.Filled.Settings else Icons.Outlined.Settings
}
