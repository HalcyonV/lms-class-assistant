package com.example.ui

import android.app.Application
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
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
import com.example.domain.ChatMessageMode
import com.example.domain.ClassSession
import com.example.domain.DiagnosticSnapshot
import com.example.domain.FarewellSettings
import com.example.domain.LmsLoginCheckState
import com.example.domain.LogCategory
import com.example.domain.OngoingSessionPolicy
import com.example.domain.OperationMode
import com.example.domain.SchedulerSnapshot
import com.example.domain.TwoSourceMergeResult
import com.example.domain.UpdateBannerKind
import com.example.network.AppUpdateCheckResult
import com.example.network.LmsSessionClient
import com.example.network.LmsSyncResult
import com.example.scheduler.ClassScheduler
import com.example.scheduler.WakeTestSnapshot
import com.example.service.ClassAssistantService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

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

    val hasActiveSession: StateFlow<Boolean> = combine(
        _hasCredentials,
        container.loginCheckState,
        liveSessions
    ) { hasCreds, loginState, sessions ->
        computeHasActiveSession(hasCreds, loginState, sessions.isNotEmpty())
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        computeHasActiveSession(
            _hasCredentials.value,
            container.loginCheckState.value,
            liveSessions.value.isNotEmpty()
        )
    )

    val displayUserName: StateFlow<String?> = combine(
        _maskedUsername,
        container.userDisplayName
    ) { masked, detected ->
        detected?.takeIf { it.isNotBlank() } ?: masked?.takeIf { it.isNotBlank() }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        container.userDisplayName.value?.takeIf { it.isNotBlank() }
            ?: _maskedUsername.value?.takeIf { it.isNotBlank() }
    )

    internal var ioDispatcher: CoroutineDispatcher = Dispatchers.IO
    private var refreshJob: Job? = null
    internal var serverClockSyncer: suspend () -> Boolean = {
        container.lmsClient.syncServerClockFromServer()
    }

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
        return Intent(Intent.ACTION_VIEW, safeUrl.toUri()).apply {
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
                ClassScheduler.scheduleAllUpcoming(app, sessions, autoJoinEnabled = true, serverClock = container.lmsClient.serverClock)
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
        if (refreshJob?.isActive == true || _syncState.value is SyncBannerState.Syncing) return
        refreshJob = viewModelScope.launch {
            _syncState.value = SyncBannerState.Syncing(syncingMessageFa)
            val creds = container.credentialVault.load()
            val currentSettings = container.settingsStore.getCurrent()

            val result = container.lmsClient.fetchAndParseMergedSchedule(
                username = creds?.username,
                password = creds?.password,
                parserConfig = currentSettings.parserConfig,
                extraBbbHost = currentSettings.extraBbbHost,
                useWebViewCookiesFirst = useWebViewCookiesFirst
            )
            handleMergedSyncResult(result, currentSettings.autoJoinEnabled)
        }
    }

    internal suspend fun handleMergedSyncResult(
        result: TwoSourceMergeResult,
        autoJoinEnabled: Boolean
    ) {
        when (result) {
            is TwoSourceMergeResult.CompleteSuccess -> {
                container.recordLoginVerification(LmsLoginCheckState.VERIFIED)
                if (!result.userDisplayName.isNullOrBlank()) {
                    container.recordUserDisplayName(result.userDisplayName)
                }
                container.repository.saveSyncedSessions(result.sessions)
                container.settingsStore.setLastSyncMillis(System.currentTimeMillis())
                val persistedSessions = container.repository.getLiveSessions()
                val summary = ClassScheduler.scheduleAllUpcoming(app, persistedSessions, autoJoinEnabled, serverClock = container.lmsClient.serverClock)
                val ongoingStarted = container.maybeAutoJoinOngoingSession(persistedSessions, autoJoinEnabled)
                refreshBedtimeReadiness()

                val msg = buildString {
                    append("${result.sessions.size} کلاس دریافت و ادغام شد.")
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
                _syncState.value = SyncBannerState.Success(msg)
                val userNote = result.userDisplayName?.let { " | کاربر: $it" }.orEmpty()
                container.recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = "همگام‌سازی دو منبع (تقویم + noderooms)",
                        loginResultFa = "نشست فعال",
                        userDisplayName = result.userDisplayName.orEmpty(),
                        extractedCount = result.sessions.size,
                        entryUrls = result.sessions.map { it.joinUrl }
                    )
                )
                container.repository.log(
                    LogCategory.SCHEDULE,
                    "$msg (تقویم: ${result.diagnostics.todayCount}، noderooms: ${result.diagnostics.nodeRoomsCount}$userNote)"
                )
            }
            is TwoSourceMergeResult.PartialFailure -> {
                // Keep cached sessions and lastSyncMillis completely untouched on any PartialFailure
                val kind = LmsSessionClient.classifyPartialFailure(result)
                val details = result.diagnosticSummary.ifBlank { null }
                val errorDetail = listOf(result.reasonFa, result.diagnosticSummary)
                    .filter { it.isNotBlank() }
                    .joinToString(" | ")
                val diagSuffix = if (result.diagnosticSummary.isNotBlank()) " | ${result.diagnosticSummary}" else ""

                when (kind) {
                    LmsSessionClient.PartialFailureKind.SSL -> {
                        container.recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = "خطای گواهی امنیتی (SSL)",
                                errorDetail = errorDetail
                            )
                        )
                        _syncState.value = SyncBannerState.Error(
                            stepFa = result.failedSourceFa,
                            messageFa = result.reasonFa,
                            details = details,
                            suggestInteractiveLogin = false,
                            suggestViewReport = true
                        )
                        container.repository.log(
                            LogCategory.ERROR,
                            LmsSessionClient.formatNetworkErrorLog(
                                stepFa = result.failedSourceFa,
                                messageFa = result.reasonFa,
                                isSslError = true
                            ) + diagSuffix
                        )
                    }
                    LmsSessionClient.PartialFailureKind.SESSION_EXPIRED,
                    LmsSessionClient.PartialFailureKind.AUTH -> {
                        container.recordLoginVerification(LmsLoginCheckState.FAILED)
                        refreshBedtimeReadiness()
                        val loginLabel = if (result.isSessionExpired) "نیاز به ورود دستی" else "ناموفق"
                        container.recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = loginLabel,
                                errorDetail = errorDetail
                            )
                        )
                        _syncState.value = SyncBannerState.Error(
                            stepFa = result.failedSourceFa,
                            messageFa = result.reasonFa,
                            details = details,
                            suggestInteractiveLogin = true,
                            suggestViewReport = false
                        )
                        container.repository.log(
                            LogCategory.AUTH,
                            "خطا در مرحله «${result.failedSourceFa}»: ${result.reasonFa}$diagSuffix"
                        )
                    }
                    LmsSessionClient.PartialFailureKind.TRANSIENT_NETWORK -> {
                        container.recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = "خطای شبکه موقت",
                                errorDetail = errorDetail
                            )
                        )
                        _syncState.value = SyncBannerState.Error(
                            stepFa = result.failedSourceFa,
                            messageFa = result.reasonFa,
                            details = details,
                            suggestInteractiveLogin = false,
                            suggestViewReport = true
                        )
                        container.repository.log(
                            LogCategory.ERROR,
                            LmsSessionClient.formatNetworkErrorLog(
                                stepFa = result.failedSourceFa,
                                messageFa = result.reasonFa,
                                isSslError = false
                            ) + diagSuffix
                        )
                    }
                    LmsSessionClient.PartialFailureKind.PARSE_OR_PARTIAL -> {
                        container.recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = "خطای دریافت/پارس جزئی",
                                errorDetail = errorDetail
                            )
                        )
                        _syncState.value = SyncBannerState.Error(
                            stepFa = result.failedSourceFa,
                            messageFa = result.reasonFa,
                            details = details,
                            suggestInteractiveLogin = false,
                            suggestViewReport = true
                        )
                        container.repository.log(
                            LogCategory.ERROR,
                            "خطای جزئی در مرحله «${result.failedSourceFa}»: ${result.reasonFa}$diagSuffix"
                        )
                    }
                }
            }
        }
    }

    fun parseCapturedWebViewCalendar(html: String) {
        saveCapturedWebViewCalendarAsync(html)
    }

    internal fun saveCapturedWebViewCalendarAsync(html: String): Job {
        return viewModelScope.launch {
            _syncState.value = SyncBannerState.Syncing()
            val currentSettings = withContext(ioDispatcher) {
                container.settingsStore.getCurrent()
            }
            val result = withContext(ioDispatcher) {
                container.lmsClient.withSessionLock {
                    val parsed = container.lmsClient.parseCalendarHtmlDirectly(
                        html = html,
                        parserConfig = currentSettings.parserConfig,
                        extraBbbHost = currentSettings.extraBbbHost
                    )
                    if (parsed is LmsSyncResult.Success) {
                        // Save verified session state, user name, and classes BEFORE releasing lock or closing dialog
                        container.recordLoginVerification(LmsLoginCheckState.VERIFIED)
                        if (!parsed.loggedInUserName.isNullOrBlank()) {
                            container.recordUserDisplayName(parsed.loggedInUserName)
                        }
                        container.repository.saveSyncedSessions(parsed.sessions)
                        container.settingsStore.setLastSyncMillis(System.currentTimeMillis())
                    }
                    parsed
                }
            }
            if (result is LmsSyncResult.Success) {
                // Close login dialog ONLY after session & parsed classes have been persisted under lock on IO
                _showWebViewLogin.value = false
                // Sync server clock after WebView login completes (off the main thread, outside session lock)
                withContext(ioDispatcher) {
                    try {
                        serverClockSyncer()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Safe fallback to existing/device clock
                    }
                }
                handleSyncResult(result, currentSettings.autoJoinEnabled, alreadyPersisted = true)
            } else {
                handleSyncResult(result, currentSettings.autoJoinEnabled, alreadyPersisted = false)
            }
        }
    }

    private suspend fun handleSyncResult(
        result: LmsSyncResult,
        autoJoinEnabled: Boolean,
        alreadyPersisted: Boolean = false
    ) {
        when (result) {
            is LmsSyncResult.Success -> {
                if (!alreadyPersisted) {
                    container.recordLoginVerification(LmsLoginCheckState.VERIFIED)
                    if (!result.loggedInUserName.isNullOrBlank()) {
                        container.recordUserDisplayName(result.loggedInUserName)
                    }
                    container.repository.saveSyncedSessions(result.sessions)
                    container.settingsStore.setLastSyncMillis(System.currentTimeMillis())
                }
                val persistedSessions = container.repository.getLiveSessions()
                val summary = ClassScheduler.scheduleAllUpcoming(app, persistedSessions, autoJoinEnabled, serverClock = container.lmsClient.serverClock)
                val ongoingStarted = container.maybeAutoJoinOngoingSession(persistedSessions, autoJoinEnabled)
                refreshBedtimeReadiness()

                val msg = buildString {
                    if (result.sessions.isEmpty()) {
                        append("ورود موفق بود؛ هیچ کلاس آنلاینی در روزهای نمایش‌داده‌شده تقویم یافت نشد")
                        if (result.emptyDaysFound > 0) {
                            append(" (${com.example.domain.PersianTextUtils.toPersianDigits(result.emptyDaysFound.toString())} روز بدون رخداد)")
                        }
                        append(".")
                    } else {
                        append("${com.example.domain.PersianTextUtils.toPersianDigits(result.sessions.size.toString())} کلاس دریافت شد.")
                        if (!autoJoinEnabled) {
                            append(" ورود خودکار غیرفعال است.")
                        } else if (summary.exactCount > 0) {
                            append(" ${com.example.domain.PersianTextUtils.toPersianDigits(summary.exactCount.toString())} آلارم دقیق تنظیم شد.")
                        }
                        if (summary.inexactCount > 0) {
                            append(" ${com.example.domain.PersianTextUtils.toPersianDigits(summary.inexactCount.toString())} آلارم تقریبی است (مجوز آلارم دقیق را فعال کنید).")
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
                val loginLabel = if (result.isSslError) "خطای گواهی امنیتی (SSL)" else "خطای شبکه"
                container.recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = loginLabel,
                        errorDetail = listOf(result.messageFa, result.diagnosticSummary).filter { it.isNotBlank() }.joinToString(" | ")
                    )
                )
                _syncState.value = SyncBannerState.Error(
                    stepFa = result.stepFa,
                    messageFa = result.messageFa,
                    details = result.diagnosticSummary.ifBlank { null },
                    suggestInteractiveLogin = !result.isSslError,
                    suggestViewReport = result.isSslError
                )
                container.repository.log(
                    LogCategory.ERROR,
                    com.example.network.LmsSessionClient.formatNetworkErrorLog(
                        stepFa = result.stepFa,
                        messageFa = result.messageFa,
                        isSslError = result.isSslError
                    ) + if (result.diagnosticSummary.isNotBlank()) " | ${result.diagnosticSummary}" else ""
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
            val summary = ClassScheduler.scheduleAllUpcoming(app, sessions, currentSettings.autoJoinEnabled, serverClock = container.lmsClient.serverClock)
            val msg = if (!currentSettings.autoJoinEnabled) {
                "ورود خودکار غیرفعال است؛ ابتدا آن را در تنظیمات روشن کنید."
            } else {
                "زمان‌بندی به‌روزرسانی شد: ${com.example.domain.PersianTextUtils.toPersianDigits(summary.exactCount.toString())} آلارم دقیق، ${com.example.domain.PersianTextUtils.toPersianDigits(summary.inexactCount.toString())} آلارم تقریبی."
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
                        putExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL, target.sourceDateLabel)
                        putExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME, container.userDisplayName.value.orEmpty())
                        putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, false)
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
            try {
                container.repository.setSessionAutoJoin(session.id, enabled)
                val currentSettings = container.settingsStore.getCurrent()
                val sessions = container.repository.getLiveSessions()
                ClassScheduler.scheduleAllUpcoming(app, sessions, currentSettings.autoJoinEnabled, serverClock = container.lmsClient.serverClock)
                val msg = if (enabled) {
                    "ورود خودکار برای «${session.title}» فعال شد."
                } else {
                    "ورود خودکار برای «${session.title}» غیرفعال شد."
                }
                _syncState.value = SyncBannerState.Success(msg)
                container.repository.log(
                    LogCategory.SCHEDULE,
                    msg,
                    classTitle = session.title
                )
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val errorMsg = "تغییر وضعیت ورود خودکار برای «${session.title}» ذخیره نشد."
                _syncState.value = SyncBannerState.Error(
                    stepFa = "تغییر ورود خودکار",
                    messageFa = errorMsg,
                    details = e.message?.takeIf { it.isNotBlank() },
                    suggestInteractiveLogin = false,
                    suggestViewReport = true
                )
                container.repository.log(
                    LogCategory.ERROR,
                    "$errorMsg${e.message?.let { " | $it" }.orEmpty()}",
                    classTitle = session.title
                )
            }
        }
    }

    fun launchRealTestRoom() {
        val testSession = ClassSession(
            id = "ui_lms_testroom",
            title = "جلسه تست برگزاری LMS",
            startTimeMillis = container.lmsClient.serverClock.adjustedNowMillis(),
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
            val current = container.settingsStore.getCurrent()
            if (current.operationMode == mode) return@launch
            container.settingsStore.setOperationMode(mode)
            val sessions = container.repository.getLiveSessions()
            val autoJoin = (mode == OperationMode.FULL_AUTO)
            val summary = ClassScheduler.scheduleAllUpcoming(app, sessions, autoJoin, serverClock = container.lmsClient.serverClock)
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
            val current = container.settingsStore.getCurrent()
            if (current.greetingEnabled == enabled &&
                current.greetingSettings.mode == (if (enabled) ChatMessageMode.AUTO else ChatMessageMode.OFF)
            ) return@launch
            container.settingsStore.setGreetingEnabled(enabled)
            container.repository.log(
                LogCategory.SYSTEM,
                if (enabled) "ارسال پیام‌های «سلام استاد وقتتون بخیر» و «خسته نباشید استاد» فعال شد." else "ارسال پیام‌های خودکار غیرفعال شد."
            )
        }
    }

    fun setGreetingMode(mode: ChatMessageMode) {
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.greetingSettings.mode == mode &&
                current.greetingEnabled == (mode != ChatMessageMode.OFF)
            ) return@launch
            container.settingsStore.setGreetingMode(mode)
            container.repository.log(
                LogCategory.SYSTEM,
                "حالت پیام سلام روی «${mode.labelFa}» تنظیم شد."
            )
        }
    }

    fun setGreetingMessageText(text: String) {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.greetingSettings.sanitizedMessageText == cleaned) return@launch
            container.settingsStore.setGreetingMessageText(cleaned)
            container.repository.log(
                LogCategory.SYSTEM,
                "متن پیام سلام ذخیره شد."
            )
        }
    }

    fun setGreetingAutoWindowMinutes(minutes: Int) {
        val snapped = com.example.domain.GreetingSettings.snapAutoWindowMinutes(minutes)
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.greetingSettings.sanitizedAutoWindowMinutes == snapped) return@launch
            container.settingsStore.setGreetingAutoWindowMinutes(snapped)
            container.repository.log(
                LogCategory.SYSTEM,
                "بازه ارسال خودکار سلام روی ${com.example.domain.PersianTextUtils.toPersianDigits(snapped.toString())} دقیقه اول کلاس تنظیم شد."
            )
        }
    }

    fun setGreetingLateMode(mode: ChatMessageMode) {
        val safeLateMode = if (mode == ChatMessageMode.OFF) ChatMessageMode.OFF else ChatMessageMode.CONFIRM
        val label = if (safeLateMode == ChatMessageMode.OFF) "ارسال نشود" else "با تأیید"
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.greetingSettings.lateMode == safeLateMode) return@launch
            container.settingsStore.setGreetingLateMode(safeLateMode)
            container.repository.log(
                LogCategory.SYSTEM,
                "رفتار پیام سلام پس از بازه خودکار روی «$label» تنظیم شد."
            )
        }
    }

    fun resetGreetingSettings() {
        val defaults = com.example.domain.GreetingSettings()
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.greetingSettings == defaults && current.greetingEnabled) return@launch
            container.settingsStore.setGreetingSettings(defaults)
            container.repository.log(
                LogCategory.SYSTEM,
                "تنظیمات پیام سلام به پیش‌فرض بازگشت."
            )
        }
    }

    fun setFarewellMode(mode: ChatMessageMode) {
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.farewellSettings.mode == mode) return@launch
            container.settingsStore.setFarewellMode(mode)
            container.repository.log(
                LogCategory.SYSTEM,
                "حالت پیام خداحافظی روی «${mode.labelFa}» تنظیم شد."
            )
        }
    }

    fun setFarewellSettings(settings: FarewellSettings) {
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.farewellSettings.mode == settings.mode &&
                current.farewellSettings.sanitizedMessageText == settings.sanitizedMessageText &&
                current.farewellSettings.sanitizedRequiredDistinctSenders == settings.sanitizedRequiredDistinctSenders &&
                current.farewellSettings.sanitizedWindowSeconds == settings.sanitizedWindowSeconds
            ) return@launch
            container.settingsStore.setFarewellSettings(settings)
            container.repository.log(
                LogCategory.SYSTEM,
                "تنظیمات پیام خداحافظی ذخیره شد (${com.example.domain.PersianTextUtils.toPersianDigits(settings.sanitizedRequiredDistinctSenders.toString())} نفر در ${com.example.domain.PersianTextUtils.toPersianDigits(settings.sanitizedWindowSeconds.toString())} ثانیه)."
            )
        }
    }

    fun resetFarewellSettings() {
        val defaults = FarewellSettings()
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.farewellSettings == defaults) return@launch
            container.settingsStore.setFarewellSettings(defaults)
            container.repository.log(
                LogCategory.SYSTEM,
                "تنظیمات پیام خداحافظی به پیش‌فرض بازگشت."
            )
        }
    }

    fun setJoinAudioEnabled(enabled: Boolean) {
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.joinAudioEnabled == enabled) return@launch
            container.settingsStore.setJoinAudioEnabled(enabled)
            container.repository.log(
                LogCategory.SYSTEM,
                if (enabled) "اتصال خودکار به صوت (فقط شنونده) فعال شد." else "اتصال خودکار به صوت غیرفعال شد."
            )
        }
    }

    fun saveParserConfig(config: CalendarParserConfig, extraBbbHost: String) {
        val safeHost = com.example.domain.LmsUrlPolicy.normalizeAllowedHost(extraBbbHost)
        val defaults = CalendarParserConfig()
        val normalizedConfig = CalendarParserConfig(
            eventRowSelector = config.eventRowSelector.trim().ifBlank { defaults.eventRowSelector },
            titleSelector = config.titleSelector.trim().ifBlank { defaults.titleSelector },
            linkSelector = config.linkSelector.trim().ifBlank { defaults.linkSelector },
            dateSelector = config.dateSelector.trim().ifBlank { defaults.dateSelector }
        )
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.parserConfig == normalizedConfig && current.extraBbbHost == safeHost) return@launch
            container.settingsStore.updateParserConfig(normalizedConfig, safeHost)
            container.repository.log(
                LogCategory.SCHEDULE,
                "تنظیمات انتخابگرهای تقویم LMS به‌روزرسانی شد."
            )
            _syncState.value = SyncBannerState.Success("تنظیمات ذخیره شد.")
        }
    }

    fun saveQuickComments(comments: List<String>) {
        val normalized = com.example.domain.QuickCommentsDefaults.decode(
            com.example.domain.QuickCommentsDefaults.encode(comments)
        )
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.quickComments == normalized) return@launch
            container.settingsStore.saveQuickComments(normalized)
            container.repository.log(
                LogCategory.SYSTEM,
                "کامنت‌های آماده جلسه ذخیره شد."
            )
        }
    }

    fun resetQuickComments() {
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.quickComments == com.example.domain.QuickCommentsDefaults.DEFAULT_COMMENTS) return@launch
            container.settingsStore.resetQuickComments()
            container.repository.log(
                LogCategory.SYSTEM,
                "کامنت‌های آماده به حالت پیش‌فرض برگشت."
            )
        }
    }

    fun setConfirmBeforeQuickComment(enabled: Boolean) {
        viewModelScope.launch {
            val current = container.settingsStore.getCurrent()
            if (current.confirmBeforeQuickComment == enabled) return@launch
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
            container.repository.clearMessageFlags()
            container.clearDiagnostic()
            container.lmsClient.serverClock.resetToDeviceClock()
            container.settingsStore.clearServerClockOffset()
            container.settingsStore.resetLastSync()
            _hasCredentials.value = false
            _maskedUsername.value = null
            _showLoginDialog.value = false
            _showWebViewLogin.value = false
            _syncState.value = SyncBannerState.Idle
            refreshBedtimeReadiness()
            container.repository.log(
                LogCategory.AUTH,
                "خروج انجام شد؛ اطلاعات ورود رمزنگاری‌شده، کوکی‌ها، کلاس‌های ذخیره‌شده، نام کاربر، آفست ساعت سرور و زمان‌بندی‌ها پاک شدند."
            )
        }
    }

    companion object {
        fun computeHasActiveSession(
            hasCredentials: Boolean,
            loginCheckState: LmsLoginCheckState,
            hasLiveSessions: Boolean
        ): Boolean = hasCredentials ||
            loginCheckState == LmsLoginCheckState.VERIFIED ||
            hasLiveSessions
    }
}
