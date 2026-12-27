package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.BuildConfig
import com.example.LmsAssistantApp
import com.example.domain.ActivityLogEntry
import com.example.domain.AppSettings
import com.example.domain.AppUpdateBannerState
import com.example.domain.AppUpdatePolicy
import com.example.domain.BedtimeReadinessEvaluator
import com.example.domain.BedtimeReadinessReport
import com.example.domain.CalendarParserConfig
import com.example.domain.ClassSession
import com.example.domain.DiagnosticSnapshot
import com.example.domain.LmsLoginCheckState
import com.example.domain.LogCategory
import com.example.domain.OngoingSessionPolicy
import com.example.domain.OperationMode
import com.example.domain.SchedulerSnapshot
import com.example.domain.UpdateBannerKind
import com.example.network.AppUpdateCheckResult
import com.example.network.LmsSyncResult
import com.example.scheduler.ClassScheduler
import com.example.scheduler.WakeTestSnapshot
import com.example.service.ClassAssistantService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

sealed class SyncBannerState {
    data object Idle : SyncBannerState()
    data class Syncing(val messageFa: String = "در حال دریافت برنامه...") : SyncBannerState()
    data class Success(val messageFa: String) : SyncBannerState()
    data class Error(
        val stepFa: String,
        val messageFa: String,
        val details: String? = null,
        val suggestInteractiveLogin: Boolean = false,
        val suggestViewReport: Boolean = false
    ) : SyncBannerState()
}

class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as LmsAssistantApp
    private val container = app.container

    val liveSessions: StateFlow<List<ClassSession>> = container.repository.observeLiveSessions()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val activityLogs: StateFlow<List<ActivityLogEntry>> = container.repository.observeLogs()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val settings: StateFlow<AppSettings> = container.settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), AppSettings())

    val schedulerSnapshot: StateFlow<SchedulerSnapshot> = ClassScheduler.snapshotFlow
    val wakeTestSnapshot: StateFlow<WakeTestSnapshot> = ClassScheduler.wakeTestFlow
    val latestDiagnosticText: StateFlow<String?> = container.latestDiagnosticText
    val serverClock: com.example.domain.ServerClock get() = container.lmsClient.serverClock

    private val _hasCredentials = MutableStateFlow(container.credentialVault.hasCredentials())
    val hasCredentials: StateFlow<Boolean> = _hasCredentials.asStateFlow()

    private val _maskedUsername = MutableStateFlow(container.credentialVault.maskedUsername())
    val maskedUsername: StateFlow<String?> = _maskedUsername.asStateFlow()

    private val _syncState = MutableStateFlow<SyncBannerState>(SyncBannerState.Idle)
    val syncState: StateFlow<SyncBannerState> = _syncState.asStateFlow()

    private val _showLoginDialog = MutableStateFlow(false)
    val showLoginDialog: StateFlow<Boolean> = _showLoginDialog.asStateFlow()

    private val _showWebViewLogin = MutableStateFlow(false)
    val showWebViewLogin: StateFlow<Boolean> = _showWebViewLogin.asStateFlow()

    private val _bedtimeReadiness = MutableStateFlow(buildReadinessReport())
    val bedtimeReadiness: StateFlow<BedtimeReadinessReport> = _bedtimeReadiness.asStateFlow()

    private val _updateBannerState = MutableStateFlow(AppUpdateBannerState())
    val updateBannerState: StateFlow<AppUpdateBannerState> = _updateBannerState.asStateFlow()

    init {
        refreshPermissionAndAlarmSnapshot()
        checkForAppUpdate()
    }

    fun checkForAppUpdate() {
        viewModelScope.launch {
            val result = container.updateChecker.checkForUpdate()
            if (result is AppUpdateCheckResult.Available) {
                val dismissed = container.settingsStore.getDismissedUpdateVersionCode()
                _updateBannerState.value = AppUpdatePolicy.evaluate(
                    currentVersionCode = BuildConfig.VERSION_CODE,
                    remote = result.info,
                    dismissedVersionCode = dismissed
                )
            } else {
                _updateBannerState.value = AppUpdateBannerState(kind = UpdateBannerKind.NONE)
            }
        }
    }

    fun dismissUpdateBanner(versionCode: Int) {
        val current = _updateBannerState.value
        if (current.kind != UpdateBannerKind.OPTIONAL || current.remoteVersionCode != versionCode) {
            return
        }
        _updateBannerState.value = AppUpdateBannerState(kind = UpdateBannerKind.NONE)
        viewModelScope.launch {
            container.settingsStore.setDismissedUpdateVersionCode(versionCode)
        }
    }

    fun createDownloadIntent(rawUrl: String): Intent {
        val safeUrl = AppUpdatePolicy.resolveSafeDownloadUrl(rawUrl)
        return Intent(Intent.ACTION_VIEW, Uri.parse(safeUrl)).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
    }

    private fun buildReadinessReport(): BedtimeReadinessReport {
        return BedtimeReadinessEvaluator.evaluate(
            hasCredentials = container.credentialVault.hasCredentials(),
            loginCheckState = container.loginCheckState.value,
            loginVerifiedAtMillis = container.loginVerifiedAtMillis.value,
            exactAlarmGranted = ClassScheduler.checkExactAlarmGrantedNullable(app),
            fullScreenIntentGranted = ClassScheduler.checkFullScreenIntentGrantedNullable(app),
            batteryUnrestricted = ClassScheduler.checkBatteryUnrestrictedNullable(app),
            notificationsGranted = ClassScheduler.checkNotificationsGrantedNullable(app)
        )
    }

    private fun refreshBedtimeReadiness() {
        _bedtimeReadiness.value = buildReadinessReport()
    }

    fun refreshPermissionAndAlarmSnapshot() {
        viewModelScope.launch {
            val currentSettings = container.settingsStore.getCurrent()
            val prevExact = ClassScheduler.snapshotFlow.value.exactAlarmGranted
            val nowExact = ClassScheduler.canScheduleExactAlarms(app)
            if (currentSettings.autoJoinEnabled && nowExact && !prevExact) {
                val sessions = container.repository.getLiveSessions()
                ClassScheduler.scheduleAllUpcoming(app, sessions, autoJoinEnabled = true)
            } else {
                ClassScheduler.refreshSnapshot(app, currentSettings.autoJoinEnabled)
            }
            ClassScheduler.refreshWakeTestSnapshot(app)
            refreshBedtimeReadiness()
        }
    }

    fun openLoginDialog() {
        _showLoginDialog.value = true
    }

    fun dismissLoginDialog() {
        _showLoginDialog.value = false
    }

    fun openWebViewLogin() {
        _showLoginDialog.value = false
        _showWebViewLogin.value = true
    }

    fun dismissWebViewLogin() {
        _showWebViewLogin.value = false
    }

    fun saveCredentialsAndSync(username: String, password: String) {
        val cleanUser = username.trim()
        if (cleanUser.isEmpty() || password.isEmpty()) {
            _syncState.value = SyncBannerState.Error(
                stepFa = "اعتبارسنجی ورودی",
                messageFa = "لطفاً نام کاربری و رمز عبور LMS را وارد کنید."
            )
            return
        }
        viewModelScope.launch {
            container.credentialVault.save(cleanUser, password)
            container.recordLoginVerification(LmsLoginCheckState.UNKNOWN)
            _hasCredentials.value = true
            _maskedUsername.value = container.credentialVault.maskedUsername()
            _showLoginDialog.value = false
            refreshBedtimeReadiness()
            container.repository.log(
                LogCategory.AUTH,
                "اطلاعات ورود با رمزنگاری Android Keystore روی دستگاه ذخیره شد (بدون ثبت رمز عبور)."
            )
            refreshSchedule(useWebViewCookiesFirst = false)
        }
    }

    fun refreshSchedule(
        useWebViewCookiesFirst: Boolean = true,
        syncingMessageFa: String = "در حال دریافت برنامه..."
    ) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState.Syncing(syncingMessageFa)
            val creds = container.credentialVault.load()
            val currentSettings = container.settingsStore.getCurrent()

            val result = container.lmsClient.fetchAndParseCalendar(
                username = creds?.username,
                password = creds?.password,
                parserConfig = currentSettings.parserConfig,
                extraBbbHost = currentSettings.extraBbbHost,
                useWebViewCookiesFirst = useWebViewCookiesFirst
            )
            handleSyncResult(result, currentSettings.autoJoinEnabled)
        }
    }

    fun parseCapturedWebViewCalendar(html: String) {
        viewModelScope.launch {
            _syncState.value = SyncBannerState.Syncing()
            val currentSettings = container.settingsStore.getCurrent()
            val result = container.lmsClient.parseCalendarHtmlDirectly(
                html = html,
                parserConfig = currentSettings.parserConfig,
                extraBbbHost = currentSettings.extraBbbHost
            )
            if (result is LmsSyncResult.Success) {
                _showWebViewLogin.value = false
            }
            handleSyncResult(result, currentSettings.autoJoinEnabled)
        }
    }

    private suspend fun handleSyncResult(result: LmsSyncResult, autoJoinEnabled: Boolean) {
        when (result) {
            is LmsSyncResult.Success -> {
                container.recordLoginVerification(LmsLoginCheckState.VERIFIED)
                container.repository.saveSyncedSessions(result.sessions)
                container.settingsStore.setLastSyncMillis(System.currentTimeMillis())
                val persistedSessions = container.repository.getLiveSessions()
                val summary = ClassScheduler.scheduleAllUpcoming(app, persistedSessions, autoJoinEnabled)
                val ongoingStarted = container.maybeAutoJoinOngoingSession(persistedSessions, autoJoinEnabled)
                refreshBedtimeReadiness()

                val msg = buildString {
                    if (result.sessions.isEmpty()) {
                        append("ورود موفق بود؛ هیچ کلاس آنلاینی در روزهای نمایش‌داده‌شده تقویم یافت نشد")
                        if (result.emptyDaysFound > 0) {
                            append(" (${result.emptyDaysFound} روز بدون رخداد)")
                        }
                        append(".")
                    } else {
                        append("${result.sessions.size} کلاس دریافت شد.")
                        if (!autoJoinEnabled) {
                            append(" ورود خودکار غیرفعال است.")
                        } else if (summary.exactCount > 0) {
                            append(" ${summary.exactCount} آلارم دقیق تنظیم شد.")
                        }
                        if (summary.inexactCount > 0) {
                            append(" ${summary.inexactCount} آلارم تقریبی است (مجوز آلارم دقیق را فعال کنید).")
                        }
                        if (ongoingStarted != null) {
                            append(" ورود فوری به «${ongoingStarted.title}» آغاز شد.")
                        }
                    }
                }
                _syncState.value = SyncBannerState.Success(msg)
                val loginNote = if (result.loggedInAutomatically) " | لاگین از داشبورد: موفق" else ""
                val userNote = result.loggedInUserName?.let { " | کاربر: $it" }.orEmpty()
                val d = result.diagnostics
                container.recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = "دریافت تقویم",
                        loginResultFa = if (result.loggedInAutomatically) "موفق (خودکار)" else "نشست فعال",
                        userDisplayName = result.loggedInUserName.orEmpty(),
                        extractedCount = result.sessions.size,
                        dayHeadersCount = result.dayHeadersFound,
                        emptyDaysCount = result.emptyDaysFound,
                        totalLinksCount = d.totalLinksCount,
                        joinFutureHrefCount = d.joinFutureHrefCount,
                        sessionTextPatternCount = d.sessionTextPatternCount,
                        rejectedInvalidHrefCount = d.rejectedInvalidHrefCount,
                        rejectedInvalidTextCount = d.rejectedInvalidTextCount,
                        rejectedNoDayHeaderCount = d.rejectedNoDayHeaderCount,
                        firstRejectedSample = d.firstRejectedSample,
                        entryUrls = result.sessions.map { it.joinUrl }
                    )
                )
                container.repository.log(
                    LogCategory.SCHEDULE,
                    "$msg (الگو: ${result.strategyUsed}$loginNote$userNote)"
                )
            }
            is LmsSyncResult.AuthError -> {
                container.recordLoginVerification(LmsLoginCheckState.FAILED)
                refreshBedtimeReadiness()
                container.recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = "ناموفق",
                        errorDetail = listOf(result.messageFa, result.diagnosticSummary).filter { it.isNotBlank() }.joinToString(" | ")
                    )
                )
                _syncState.value = SyncBannerState.Error(
                    stepFa = result.stepFa,
                    messageFa = result.messageFa,
                    details = result.diagnosticSummary.ifBlank { null },
                    suggestInteractiveLogin = true
                )
                container.repository.log(
                    LogCategory.AUTH,
                    "خطا در مرحله «${result.stepFa}»: ${result.messageFa}" +
                        if (result.diagnosticSummary.isNotBlank()) " | ${result.diagnosticSummary}" else ""
                )
            }
            is LmsSyncResult.NeedsInteractiveLogin -> {
                container.recordLoginVerification(LmsLoginCheckState.FAILED)
                refreshBedtimeReadiness()
                container.recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = "نیاز به ورود دستی",
                        errorDetail = listOf(result.messageFa, result.diagnosticSummary).filter { it.isNotBlank() }.joinToString(" | ")
                    )
                )
                _syncState.value = SyncBannerState.Error(
                    stepFa = result.stepFa,
                    messageFa = result.messageFa,
                    details = result.diagnosticSummary.ifBlank { null },
                    suggestInteractiveLogin = true
                )
                container.repository.log(
                    LogCategory.AUTH,
                    "نیاز به ورود دستی در مرحله «${result.stepFa}»: ${result.messageFa}" +
                        if (result.diagnosticSummary.isNotBlank()) " | ${result.diagnosticSummary}" else ""
                )
            }
            is LmsSyncResult.NetworkError -> {
                container.recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = "خطای شبکه",
                        errorDetail = listOf(result.messageFa, result.diagnosticSummary).filter { it.isNotBlank() }.joinToString(" | ")
                    )
                )
                _syncState.value = SyncBannerState.Error(
                    stepFa = result.stepFa,
                    messageFa = result.messageFa,
                    details = result.diagnosticSummary.ifBlank { null },
                    suggestInteractiveLogin = true
                )
                container.repository.log(
                    LogCategory.ERROR,
                    "خطای شبکه در مرحله «${result.stepFa}»: ${result.messageFa}" +
                        if (result.diagnosticSummary.isNotBlank()) " | ${result.diagnosticSummary}" else ""
                )
            }
            is LmsSyncResult.ParseError -> {
                val d = result.diagnostics
                val loginLabel = when {
                    result.loggedInAutomatically -> "موفق (خودکار)"
                    d.dayHeadersCount > 0 -> "نشست فعال"
                    else -> "انجام شد"
                }
                container.recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = loginLabel,
                        userDisplayName = result.loggedInUserName.orEmpty(),
                        extractedCount = 0,
                        dayHeadersCount = d.dayHeadersCount,
                        emptyDaysCount = d.emptyDaysCount,
                        totalLinksCount = d.totalLinksCount,
                        joinFutureHrefCount = d.joinFutureHrefCount,
                        sessionTextPatternCount = d.sessionTextPatternCount,
                        rejectedInvalidHrefCount = d.rejectedInvalidHrefCount,
                        rejectedInvalidTextCount = d.rejectedInvalidTextCount,
                        rejectedNoDayHeaderCount = d.rejectedNoDayHeaderCount,
                        firstRejectedSample = d.firstRejectedSample,
                        errorDetail = result.messageFa
                    )
                )
                _syncState.value = SyncBannerState.Error(
                    stepFa = result.stepFa,
                    messageFa = result.messageFa,
                    details = result.diagnosticSummary,
                    suggestInteractiveLogin = !result.hasNonEmptyDays,
                    suggestViewReport = true
                )
                container.repository.log(
                    LogCategory.ERROR,
                    "خطای پارس در مرحله «${result.stepFa}»: ${result.messageFa} | ${result.diagnosticSummary}"
                )
            }
        }
    }

    fun rescheduleNow() {
        viewModelScope.launch {
            val currentSettings = container.settingsStore.getCurrent()
            val sessions = container.repository.getLiveSessions()
            val summary = ClassScheduler.scheduleAllUpcoming(app, sessions, currentSettings.autoJoinEnabled)
            val msg = if (!currentSettings.autoJoinEnabled) {
                "ورود خودکار غیرفعال است؛ ابتدا آن را در تنظیمات روشن کنید."
            } else {
                "زمان‌بندی به‌روزرسانی شد: ${summary.exactCount} آلارم دقیق، ${summary.inexactCount} آلارم تقریبی."
            }
            _syncState.value = SyncBannerState.Success(msg)
            container.repository.log(LogCategory.SCHEDULE, msg)
        }
    }

    fun launchLiveSessionNow(session: ClassSession) {
        val isTestRoom = session.id == ClassScheduler.WAKE_TEST_CLASS_ID || session.id == "ui_lms_testroom"
        val isManual = settings.value.operationMode == OperationMode.MANUAL_AUTO_CHAT
        viewModelScope.launch {
            val check = container.lmsClient.withSessionLock {
                val latestSession = if (isTestRoom) {
                    session
                } else {
                    container.repository.getSessionById(session.id) ?: session
                }
                val serverNow = container.lmsClient.serverClock.adjustedNowMillis()
                OngoingSessionPolicy.validateLiveJoinAttempt(
                    session = latestSession,
                    serverClock = container.lmsClient.serverClock,
                    nowMillis = serverNow,
                    allowTestRoom = isTestRoom
                )
            }

            when (check) {
                is OngoingSessionPolicy.LiveJoinCheckResult.NeedsQuickRefresh -> {
                    val alreadySyncing = _syncState.value is SyncBannerState.Syncing
                    val stepLabel = if (check.isEnded) "جلسه پایان یافته" else "نبود لینک زنده"
                    _syncState.value = SyncBannerState.Error(
                        stepFa = stepLabel,
                        messageFa = check.reasonFa,
                        details = null,
                        suggestInteractiveLogin = false,
                        suggestViewReport = false
                    )
                    container.repository.log(
                        LogCategory.SESSION,
                        check.reasonFa,
                        classTitle = session.title
                    )
                    if (!alreadySyncing) {
                        refreshSchedule(
                            useWebViewCookiesFirst = true,
                            syncingMessageFa = check.reasonFa
                        )
                    }
                }
                is OngoingSessionPolicy.LiveJoinCheckResult.ReadyToJoin -> {
                    val target = check.session
                    val intent = Intent(app, ClassAssistantService::class.java).apply {
                        action = ClassAssistantService.ACTION_START_SESSION
                        putExtra(ClassScheduler.EXTRA_CLASS_ID, target.id)
                        putExtra(ClassScheduler.EXTRA_CLASS_TITLE, target.title)
                        putExtra(ClassScheduler.EXTRA_JOIN_URL, target.joinUrl)
                        putExtra(ClassScheduler.EXTRA_START_TIME, target.startTimeMillis)
                        putExtra(ClassScheduler.EXTRA_END_TIME, target.endTimeMillis)
                        putExtra(ClassScheduler.EXTRA_MANUAL_MODE, isManual)
                        putExtra(ClassScheduler.EXTRA_LATE_JOIN, check.isLateJoin)
                    }
                    try {
                        ContextCompat.startForegroundService(app, intent)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        val errorMsg = "امکان باز کردن جلسه فراهم نشد (${e.javaClass.simpleName}). لطفاً دوباره تلاش کنید."
                        _syncState.value = SyncBannerState.Error(
                            stepFa = "ورود به جلسه",
                            messageFa = errorMsg,
                            details = e.message,
                            suggestInteractiveLogin = false
                        )
                        container.repository.log(
                            LogCategory.ERROR,
                            errorMsg,
                            classTitle = target.title
                        )
                    }
                }
            }
        }
    }

    fun toggleSessionAutoJoin(session: ClassSession, enabled: Boolean) {
        viewModelScope.launch {
            container.repository.setSessionAutoJoin(session.id, enabled)
            val currentSettings = container.settingsStore.getCurrent()
            val sessions = container.repository.getLiveSessions()
            ClassScheduler.scheduleAllUpcoming(app, sessions, currentSettings.autoJoinEnabled)
            container.repository.log(
                LogCategory.SCHEDULE,
                if (enabled) {
                    "ورود خودکار برای «${session.title}» فعال شد."
                } else {
                    "ورود خودکار برای «${session.title}» غیرفعال شد."
                },
                classTitle = session.title
            )
        }
    }

    fun launchRealTestRoom() {
        val testSession = ClassSession(
            id = "ui_lms_testroom",
            title = "جلسه تست برگزاری LMS",
            startTimeMillis = System.currentTimeMillis(),
            endTimeMillis = 0L,
            joinUrl = com.example.domain.LmsUrlPolicy.OFFICIAL_TEST_ROOM_URL
        )
        launchLiveSessionNow(testSession)
    }

    fun scheduleWakeUpTest() {
        viewModelScope.launch {
            val snap = ClassScheduler.scheduleWakeUpTest(app)
            val timeStr = com.example.domain.PersianTextUtils.formatTehranTime(snap.triggerAtMillis)
            val modeFa = if (snap.isExact) "آلارم دقیق (setAlarmClock)" else "آلارم تقریبی (مجوز آلارم دقیق خاموش است)"
            val fsFa = if (ClassScheduler.canUseFullScreenIntent(app)) {
                "نمایش تمام‌صفحه روی قفل: فعال"
            } else {
                "نمایش تمام‌صفحه روی قفل: خاموش"
            }
            container.repository.log(
                LogCategory.SCHEDULE,
                "تست بیدار شدن برای ساعت $timeStr (۲ دقیقه دیگر) با $modeFa ثبت شد ($fsFa).",
                classTitle = ClassScheduler.WAKE_TEST_TITLE
            )
        }
    }

    fun cancelWakeUpTest() {
        viewModelScope.launch {
            val cancelled = ClassScheduler.cancelWakeUpTest(app)
            if (cancelled) {
                container.repository.log(
                    LogCategory.SCHEDULE,
                    "تست بیدار شدن قبل از اجرا لغو شد.",
                    classTitle = ClassScheduler.WAKE_TEST_TITLE
                )
            }
        }
    }

    fun stopActiveService() {
        ClassAssistantService.stop(app)
    }

    fun setOperationMode(mode: OperationMode) {
        viewModelScope.launch {
            container.settingsStore.setOperationMode(mode)
            val sessions = container.repository.getLiveSessions()
            val autoJoin = (mode == OperationMode.FULL_AUTO)
            val summary = ClassScheduler.scheduleAllUpcoming(app, sessions, autoJoin)
            container.repository.log(
                LogCategory.SYSTEM,
                if (autoJoin) {
                    "حالت «خودکار کامل» فعال شد (${summary.exactCount} آلارم دقیق، ${summary.inexactCount} تقریبی — ۳ دقیقه قبل از کلاس)."
                } else {
                    "حالت «دستی با پیام خودکار» فعال شد؛ آلارم‌های ورود خودکار لغو شدند اما هنگام باز کردن کلاس، صوت و پیام‌های خودکار فعال می‌مانند."
                }
            )
        }
    }

    fun setAutoJoin(enabled: Boolean) {
        setOperationMode(if (enabled) OperationMode.FULL_AUTO else OperationMode.MANUAL_AUTO_CHAT)
    }

    fun setGreetingEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsStore.setGreetingEnabled(enabled)
            container.repository.log(
                LogCategory.SYSTEM,
                if (enabled) "ارسال پیام‌های «سلام استاد وقتتون بخیر» و «خسته نباشید استاد» فعال شد." else "ارسال پیام‌های خودکار غیرفعال شد."
            )
        }
    }

    fun setJoinAudioEnabled(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsStore.setJoinAudioEnabled(enabled)
            container.repository.log(
                LogCategory.SYSTEM,
                if (enabled) "اتصال خودکار به صوت (فقط شنونده) فعال شد." else "اتصال خودکار به صوت غیرفعال شد."
            )
        }
    }

    fun saveParserConfig(config: CalendarParserConfig, extraBbbHost: String) {
        viewModelScope.launch {
            container.settingsStore.updateParserConfig(config, extraBbbHost)
            container.repository.log(
                LogCategory.SCHEDULE,
                "تنظیمات انتخابگرهای تقویم LMS به‌روزرسانی شد."
            )
            _syncState.value = SyncBannerState.Success("تنظیمات ذخیره شد.")
        }
    }

    fun saveQuickComments(comments: List<String>) {
        viewModelScope.launch {
            container.settingsStore.saveQuickComments(comments)
            container.repository.log(
                LogCategory.SYSTEM,
                "کامنت‌های آماده جلسه ذخیره شد."
            )
        }
    }

    fun resetQuickComments() {
        viewModelScope.launch {
            container.settingsStore.resetQuickComments()
            container.repository.log(
                LogCategory.SYSTEM,
                "کامنت‌های آماده به حالت پیش‌فرض برگشت."
            )
        }
    }

    fun setConfirmBeforeQuickComment(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsStore.setConfirmBeforeQuickComment(enabled)
            container.repository.log(
                LogCategory.SYSTEM,
                if (enabled) {
                    "تأیید قبل از ارسال کامنت آماده فعال شد."
                } else {
                    "تأیید قبل از ارسال کامنت آماده خاموش شد (ارسال مستقیم)."
                }
            )
        }
    }

    fun clearLogs() {
        viewModelScope.launch {
            container.repository.clearLogs()
        }
    }

    fun logoutAndClearAllData() {
        viewModelScope.launch {
            stopActiveService()
            ClassScheduler.cancelAllWork(app)
            container.credentialVault.clear()
            container.lmsClient.clearSessionCookiesSafely()
            container.repository.clearAllSessions()
            container.clearDiagnostic()
            container.settingsStore.resetLastSync()
            _hasCredentials.value = false
            _maskedUsername.value = null
            _syncState.value = SyncBannerState.Idle
            refreshBedtimeReadiness()
            container.repository.log(
                LogCategory.AUTH,
                "خروج انجام شد؛ اطلاعات ورود رمزنگاری‌شده، کوکی‌ها، کلاس‌های ذخیره‌شده و زمان‌بندی‌ها پاک شدند."
            )
        }
    }
}
