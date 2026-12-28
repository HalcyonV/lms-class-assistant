package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.example.data.AppDatabase
import com.example.data.KeystoreCredentialVault
import com.example.data.LocalRepository
import com.example.data.SettingsStore
import com.example.domain.ClassSession
import com.example.domain.DiagnosticSnapshot
import com.example.domain.LmsLoginCheckState
import com.example.domain.LogCategory
import com.example.domain.OngoingSessionPolicy
import com.example.domain.TwoSourceMergeResult
import com.example.network.AppUpdateChecker
import com.example.network.LmsSessionClient
import com.example.scheduler.ClassScheduler
import com.example.service.ClassAssistantService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock

class AppContainer(private val context: Context) {
    val database: AppDatabase by lazy { AppDatabase.getInstance(context) }
    val repository: LocalRepository by lazy { LocalRepository(database) }
    val credentialVault: KeystoreCredentialVault by lazy { KeystoreCredentialVault(context) }
    val settingsStore: SettingsStore by lazy { SettingsStore(context) }
    private val containerScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val lmsClient: LmsSessionClient by lazy {
        LmsSessionClient(
            onServerClockUpdated = { offsetMillis ->
                containerScope.launch {
                    runCatching { settingsStore.saveServerClockOffsetMillis(offsetMillis) }
                }
            }
        )
    }
    val updateChecker: AppUpdateChecker by lazy { AppUpdateChecker() }

    private val diagPrefs by lazy { context.getSharedPreferences("lms_diagnostics", Context.MODE_PRIVATE) }
    private val _latestDiagnostic = MutableStateFlow(diagPrefs.getString("last_report", null))
    val latestDiagnosticText: StateFlow<String?> = _latestDiagnostic.asStateFlow()

    private val _loginCheckState = MutableStateFlow(loadLoginCheckState())
    val loginCheckState: StateFlow<LmsLoginCheckState> = _loginCheckState.asStateFlow()

    private val _loginVerifiedAtMillis = MutableStateFlow(diagPrefs.getLong("login_verified_at", 0L))
    val loginVerifiedAtMillis: StateFlow<Long> = _loginVerifiedAtMillis.asStateFlow()

    private val _userDisplayName = MutableStateFlow(
        diagPrefs.getString("user_display_name", null)?.takeIf { it.isNotBlank() }
    )
    val userDisplayName: StateFlow<String?> = _userDisplayName.asStateFlow()

    private fun loadLoginCheckState(): LmsLoginCheckState {
        val raw = diagPrefs.getString("login_check_state", null)
        return runCatching {
            if (raw != null) LmsLoginCheckState.valueOf(raw) else LmsLoginCheckState.UNKNOWN
        }.getOrDefault(LmsLoginCheckState.UNKNOWN)
    }

    fun recordLoginVerification(state: LmsLoginCheckState, verifiedAtMillis: Long = System.currentTimeMillis()) {
        val savedTimestamp = if (state == LmsLoginCheckState.VERIFIED) verifiedAtMillis else 0L
        diagPrefs.edit {
            putString("login_check_state", state.name)
            putLong("login_verified_at", savedTimestamp)
        }
        _loginCheckState.value = state
        _loginVerifiedAtMillis.value = savedTimestamp
    }

    fun recordUserDisplayName(name: String?) {
        val cleaned = name?.trim()?.takeIf { it.isNotEmpty() } ?: return
        diagPrefs.edit {
            putString("user_display_name", cleaned)
        }
        _userDisplayName.value = cleaned
    }

    fun recordDiagnostic(snapshot: DiagnosticSnapshot) {
        val text = snapshot.buildCopyableText()
        diagPrefs.edit { putString("last_report", text) }
        _latestDiagnostic.value = text
    }

    private val autoJoinedOngoingLock = Any()
    private val autoJoinedOngoingIds = mutableSetOf<String>()

    fun clearDiagnostic() {
        synchronized(autoJoinedOngoingLock) {
            autoJoinedOngoingIds.clear()
        }
        diagPrefs.edit {
            remove("last_report")
            remove("login_check_state")
            remove("login_verified_at")
            remove("user_display_name")
        }
        _latestDiagnostic.value = null
        _loginCheckState.value = LmsLoginCheckState.UNKNOWN
        _loginVerifiedAtMillis.value = 0L
        _userDisplayName.value = null
    }

    suspend fun maybeAutoJoinOngoingSession(
        sessions: List<ClassSession>,
        autoJoinEnabled: Boolean,
        nowMillis: Long = lmsClient.serverClock.adjustedNowMillis()
    ): ClassSession? = lmsClient.sessionMutex.withLock {
        if (!autoJoinEnabled) return@withLock null
        if (ClassAssistantService.activeState.value.isRunning) return@withLock null
        val alreadyJoined = synchronized(autoJoinedOngoingLock) { autoJoinedOngoingIds.toSet() }
        val candidate = OngoingSessionPolicy.findOngoingAutoJoinCandidate(
            sessions = sessions,
            globalAutoJoinEnabled = true,
            nowMillis = nowMillis,
            alreadyAutoJoinedIds = alreadyJoined
        ) ?: return@withLock null

        val check = OngoingSessionPolicy.validateLiveJoinAttempt(
            session = candidate,
            serverClock = lmsClient.serverClock,
            nowMillis = nowMillis,
            allowTestRoom = false
        )
        if (check !is OngoingSessionPolicy.LiveJoinCheckResult.ReadyToJoin) {
            return@withLock null
        }

        synchronized(autoJoinedOngoingLock) {
            autoJoinedOngoingIds.add(candidate.id)
        }
        val isLate = check.isLateJoin
        val serviceIntent = Intent(context, ClassAssistantService::class.java).apply {
            action = ClassAssistantService.ACTION_START_SESSION
            putExtra(ClassScheduler.EXTRA_CLASS_ID, candidate.id)
            putExtra(ClassScheduler.EXTRA_CLASS_TITLE, candidate.title)
            putExtra(ClassScheduler.EXTRA_JOIN_URL, candidate.joinUrl)
            putExtra(ClassScheduler.EXTRA_START_TIME, candidate.startTimeMillis)
            putExtra(ClassScheduler.EXTRA_END_TIME, candidate.endTimeMillis)
            putExtra(ClassScheduler.EXTRA_MANUAL_MODE, false)
            putExtra(ClassScheduler.EXTRA_LATE_JOIN, isLate)
            putExtra(ClassScheduler.EXTRA_TRIGGERED_BY_AUTO_JOIN, true)
        }
        try {
            ContextCompat.startForegroundService(context, serviceIntent)
            repository.log(
                LogCategory.SESSION,
                if (isLate) {
                    "کلاس در حال برگزاری شناسایی شد؛ ورود فوری آغاز شد (ارسال سلام منوط به تأیید شما است)."
                } else {
                    "کلاس در حال برگزاری شناسایی شد؛ ورود خودکار آغاز شد."
                },
                classTitle = candidate.title
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            repository.log(
                LogCategory.ERROR,
                "شروع خودکار کلاس در حال برگزاری مسدود شد (${e.javaClass.simpleName})؛ اعلان ورود فوری نمایش داده شد.",
                classTitle = candidate.title
            )
            ClassAssistantService.postFullScreenAlarmNotification(
                context = context,
                classId = candidate.id,
                classTitle = candidate.title,
                joinUrl = candidate.joinUrl,
                startTimeMillis = candidate.startTimeMillis,
                endTimeMillis = candidate.endTimeMillis,
                isManualMode = false,
                messageText = "کلاس در حال برگزاری است — برای ورود فوری لمس کنید.",
                isLateJoin = isLate,
                triggeredByAutoJoin = true
            )
        }
        candidate
    }

    suspend fun syncScheduleSilently(): Boolean {
        val creds = credentialVault.load()
        val settings = settingsStore.getCurrent()
        val result = lmsClient.fetchAndParseMergedSchedule(
            username = creds?.username,
            password = creds?.password,
            parserConfig = settings.parserConfig,
            extraBbbHost = settings.extraBbbHost
        )
        return handleSilentSyncResult(result, settings.autoJoinEnabled)
    }

    internal suspend fun handleSilentSyncResult(
        result: TwoSourceMergeResult,
        autoJoinEnabled: Boolean
    ): Boolean {
        return when (result) {
            is TwoSourceMergeResult.CompleteSuccess -> {
                repository.saveSyncedSessions(result.sessions)
                settingsStore.setLastSyncMillis(System.currentTimeMillis())
                recordLoginVerification(LmsLoginCheckState.VERIFIED)
                if (!result.userDisplayName.isNullOrBlank()) {
                    recordUserDisplayName(result.userDisplayName)
                }
                val persistedSessions = repository.getLiveSessions()
                val summary = ClassScheduler.scheduleAllUpcoming(
                    context = context,
                    sessions = persistedSessions,
                    autoJoinEnabled = autoJoinEnabled,
                    enqueueBackupWorker = false,
                    serverClock = lmsClient.serverClock
                )
                val ongoingStarted = maybeAutoJoinOngoingSession(persistedSessions, autoJoinEnabled)
                recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = "همگام‌سازی پس‌زمینه",
                        loginResultFa = "نشست فعال",
                        userDisplayName = result.userDisplayName.orEmpty(),
                        extractedCount = result.sessions.size,
                        entryUrls = result.sessions.map { it.joinUrl }
                    )
                )
                val ongoingNote = ongoingStarted?.let { " | ورود فوری به «${it.title}» آغاز شد." }.orEmpty()
                repository.log(
                    LogCategory.SCHEDULE,
                    "${result.sessions.size} کلاس از همگام‌سازی پس‌زمینه دریافت شد (${summary.exactCount} آلارم دقیق، ${summary.inexactCount} تقریبی).$ongoingNote"
                )
                true
            }
            is TwoSourceMergeResult.PartialFailure -> {
                // Always preserve existing cached sessions and lastSyncMillis on PartialFailure
                val kind = LmsSessionClient.classifyPartialFailure(result)
                val errorDetail = listOf(result.reasonFa, result.diagnosticSummary)
                    .filter { it.isNotBlank() }
                    .joinToString(" | ")
                val diagSuffix = if (result.diagnosticSummary.isNotBlank()) " | ${result.diagnosticSummary}" else ""

                when (kind) {
                    LmsSessionClient.PartialFailureKind.SSL -> {
                        recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = "خطای گواهی امنیتی (SSL)",
                                errorDetail = errorDetail
                            )
                        )
                        repository.log(
                            LogCategory.ERROR,
                            "خطای گواهی امنیتی (SSL) در پس‌زمینه؛ کش قبلی حفظ شد. " +
                                LmsSessionClient.formatNetworkErrorLog(
                                    stepFa = result.failedSourceFa,
                                    messageFa = result.reasonFa,
                                    isSslError = true
                                ) + diagSuffix
                        )
                    }
                    LmsSessionClient.PartialFailureKind.SESSION_EXPIRED,
                    LmsSessionClient.PartialFailureKind.AUTH -> {
                        recordLoginVerification(LmsLoginCheckState.FAILED)
                        val loginLabel = if (result.isSessionExpired) "نیاز به ورود دستی" else "ناموفق"
                        recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = loginLabel,
                                errorDetail = errorDetail
                            )
                        )
                        repository.log(
                            LogCategory.AUTH,
                            "خطای نشست/ورود در پس‌زمینه؛ کش قبلی حفظ شد. مرحله «${result.failedSourceFa}»: ${result.reasonFa}$diagSuffix"
                        )
                    }
                    LmsSessionClient.PartialFailureKind.TRANSIENT_NETWORK -> {
                        recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = "خطای شبکه موقت",
                                errorDetail = errorDetail
                            )
                        )
                        repository.log(
                            LogCategory.ERROR,
                            "خطای شبکه موقت در پس‌زمینه؛ کش قبلی حفظ شد. " +
                                LmsSessionClient.formatNetworkErrorLog(
                                    stepFa = result.failedSourceFa,
                                    messageFa = result.reasonFa,
                                    isSslError = false
                                ) + diagSuffix
                        )
                    }
                    LmsSessionClient.PartialFailureKind.PARSE_OR_PARTIAL -> {
                        recordDiagnostic(
                            DiagnosticSnapshot(
                                timestampMillis = System.currentTimeMillis(),
                                stageFa = result.failedSourceFa,
                                loginResultFa = "خطای دریافت/پارس جزئی",
                                errorDetail = errorDetail
                            )
                        )
                        repository.log(
                            LogCategory.ERROR,
                            "خطای جزئی در همگام‌سازی پس‌زمینه؛ کش قبلی حفظ شد. مرحله «${result.failedSourceFa}»: ${result.reasonFa}$diagSuffix"
                        )
                    }
                }
                false
            }
        }
    }
}

class LmsAssistantApp : Application() {
    lateinit var container: AppContainer
        private set

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        ClassAssistantService.ensureNotificationChannel(this)
        appScope.launch {
            try {
                val (savedOffset, synced) = container.settingsStore.loadServerClockOffset()
                if (synced) {
                    container.lmsClient.serverClock.restoreOffset(savedOffset, markSynced = true)
                }
                container.repository.purgeInvalidLiveSessions(
                    serverNowMillis = container.lmsClient.serverClock.adjustedNowMillis()
                )
                val settings = container.settingsStore.getCurrent()
                ClassScheduler.refreshSnapshot(this@LmsAssistantApp, settings.autoJoinEnabled)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Safe ignore if process/context tears down during startup refresh
            }
        }
    }

    fun rescheduleFromStorage(
        resetServerClock: Boolean = false,
        onComplete: () -> Unit = {}
    ) {
        appScope.launch {
            try {
                if (resetServerClock) {
                    container.lmsClient.serverClock.resetToDeviceClock()
                    container.settingsStore.clearServerClockOffset()
                }
                val settings = container.settingsStore.getCurrent()
                val sessions = container.repository.getLiveSessions()
                ClassScheduler.scheduleAllUpcoming(
                    context = this@LmsAssistantApp,
                    sessions = sessions,
                    autoJoinEnabled = settings.autoJoinEnabled,
                    serverClock = container.lmsClient.serverClock
                )
            } finally {
                onComplete()
            }
        }
    }
}
