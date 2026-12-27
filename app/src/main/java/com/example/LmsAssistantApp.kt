package com.example

import android.app.Application
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.example.data.AppDatabase
import com.example.data.KeystoreCredentialVault
import com.example.data.LocalRepository
import com.example.data.SettingsStore
import com.example.domain.ClassSession
import com.example.domain.DiagnosticSnapshot
import com.example.domain.LmsLoginCheckState
import com.example.domain.LogCategory
import com.example.domain.OngoingSessionPolicy
import com.example.network.AppUpdateChecker
import com.example.network.LmsSessionClient
import com.example.network.LmsSyncResult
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

    private fun loadLoginCheckState(): LmsLoginCheckState {
        val raw = diagPrefs.getString("login_check_state", null)
        return runCatching {
            if (raw != null) LmsLoginCheckState.valueOf(raw) else LmsLoginCheckState.UNKNOWN
        }.getOrDefault(LmsLoginCheckState.UNKNOWN)
    }

    fun recordLoginVerification(state: LmsLoginCheckState, verifiedAtMillis: Long = System.currentTimeMillis()) {
        val savedTimestamp = if (state == LmsLoginCheckState.VERIFIED) verifiedAtMillis else 0L
        diagPrefs.edit()
            .putString("login_check_state", state.name)
            .putLong("login_verified_at", savedTimestamp)
            .apply()
        _loginCheckState.value = state
        _loginVerifiedAtMillis.value = savedTimestamp
    }

    fun recordDiagnostic(snapshot: DiagnosticSnapshot) {
        val text = snapshot.buildCopyableText()
        diagPrefs.edit().putString("last_report", text).apply()
        _latestDiagnostic.value = text
    }

    private val autoJoinedOngoingLock = Any()
    private val autoJoinedOngoingIds = mutableSetOf<String>()

    fun clearDiagnostic() {
        synchronized(autoJoinedOngoingLock) {
            autoJoinedOngoingIds.clear()
        }
        diagPrefs.edit()
            .remove("last_report")
            .remove("login_check_state")
            .remove("login_verified_at")
            .apply()
        _latestDiagnostic.value = null
        _loginCheckState.value = LmsLoginCheckState.UNKNOWN
        _loginVerifiedAtMillis.value = 0L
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
                isLateJoin = isLate
            )
        }
        candidate
    }

    suspend fun syncScheduleSilently(): Boolean {
        val creds = credentialVault.load()
        val settings = settingsStore.getCurrent()
        val result = lmsClient.fetchAndParseCalendar(
            username = creds?.username,
            password = creds?.password,
            parserConfig = settings.parserConfig,
            extraBbbHost = settings.extraBbbHost
        )
        return when (result) {
            is LmsSyncResult.Success -> {
                repository.saveSyncedSessions(result.sessions)
                settingsStore.setLastSyncMillis(System.currentTimeMillis())
                recordLoginVerification(LmsLoginCheckState.VERIFIED)
                val persistedSessions = repository.getLiveSessions()
                val summary = ClassScheduler.scheduleAllUpcoming(context, persistedSessions, settings.autoJoinEnabled)
                val ongoingStarted = maybeAutoJoinOngoingSession(persistedSessions, settings.autoJoinEnabled)
                recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = "همگام‌سازی پس‌زمینه",
                        loginResultFa = if (result.loggedInAutomatically) "موفق (خودکار)" else "نشست فعال",
                        userDisplayName = result.loggedInUserName.orEmpty(),
                        extractedCount = result.sessions.size,
                        dayHeadersCount = result.dayHeadersFound,
                        emptyDaysCount = result.emptyDaysFound,
                        entryUrls = result.sessions.map { it.joinUrl }
                    )
                )
                val ongoingNote = ongoingStarted?.let { " | ورود فوری به «${it.title}» آغاز شد." }.orEmpty()
                repository.log(
                    LogCategory.SCHEDULE,
                    "${result.sessions.size} کلاس از تقویم LMS دریافت شد (${summary.exactCount} آلارم دقیق، ${summary.inexactCount} تقریبی).$ongoingNote"
                )
                true
            }
            is LmsSyncResult.AuthError -> {
                recordLoginVerification(LmsLoginCheckState.FAILED)
                recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = "ناموفق",
                        errorDetail = result.messageFa
                    )
                )
                repository.log(LogCategory.AUTH, "مرحله «${result.stepFa}»: ${result.messageFa}")
                false
            }
            is LmsSyncResult.NeedsInteractiveLogin -> {
                recordLoginVerification(LmsLoginCheckState.FAILED)
                recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = "نیاز به ورود دستی",
                        errorDetail = result.messageFa
                    )
                )
                repository.log(LogCategory.AUTH, "مرحله «${result.stepFa}»: ${result.messageFa}")
                false
            }
            is LmsSyncResult.NetworkError -> {
                recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = "خطای شبکه",
                        errorDetail = result.messageFa
                    )
                )
                repository.log(LogCategory.ERROR, "مرحله «${result.stepFa}»: ${result.messageFa}")
                false
            }
            is LmsSyncResult.ParseError -> {
                recordDiagnostic(
                    DiagnosticSnapshot(
                        timestampMillis = System.currentTimeMillis(),
                        stageFa = result.stepFa,
                        loginResultFa = "انجام شد",
                        errorDetail = "${result.messageFa} | ${result.diagnosticSummary}"
                    )
                )
                repository.log(LogCategory.ERROR, "مرحله «${result.stepFa}»: ${result.messageFa} | ${result.diagnosticSummary}")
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

    fun rescheduleFromStorage(onComplete: () -> Unit = {}) {
        appScope.launch {
            try {
                val settings = container.settingsStore.getCurrent()
                val sessions = container.repository.getLiveSessions()
                ClassScheduler.scheduleAllUpcoming(this@LmsAssistantApp, sessions, settings.autoJoinEnabled)
            } finally {
                onComplete()
            }
        }
    }
}
