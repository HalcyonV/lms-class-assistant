package com.example.session

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import androidx.core.net.toUri
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.ui.NimkatAlertDialog
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.example.LmsAssistantApp
import com.example.domain.ChatMessageMode
import com.example.domain.ChatTimePolicy
import com.example.domain.ClassSession
import com.example.domain.DiagnosticSnapshot
import com.example.domain.FarewellChatCounter
import com.example.domain.FarewellSettings
import com.example.domain.GreetingSettings
import com.example.domain.LmsUrlPolicy
import com.example.domain.LogCategory
import com.example.domain.OngoingSessionPolicy
import com.example.domain.PersianTextUtils
import com.example.domain.QuickCommentsDefaults
import com.example.domain.SessionStatus
import com.example.domain.TimeAwareChatAction
import com.example.domain.UserAttendanceStatus
import com.example.network.WebViewSessionPrepResult
import com.example.scheduler.ClassScheduler
import com.example.scheduler.WakeTestStatus
import com.example.service.ClassAssistantService
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener

/**
 * Listener-only BigBlueButton WebView activity.
 * Ensures:
 * - Real BBB UI (slides, users list, chat) renders visibly with loading overlay & clear error UI (never blank/dark silent screen).
 * - Step-by-step Persian status badges with checkmarks (entry, listen-only audio, greeting).
 * - Mobile BBB chat side panel opens automatically before sending greeting, closing, or quick comments.
 * - Microphone, webcam, and screen capture stay strictly OFF; watchdog only clicks «تنها شنونده» / «پیوستن به صوت جلسه» without refreshing on silence.
 * - Fully clickable WebView with ZERO setOnTouchListener.
 */
class SessionActivity : ComponentActivity() {

    private enum class ActiveMessageKind {
        GREETING,
        FAREWELL
    }

    private data class QueuedAutoMessage(
        val kind: ActiveMessageKind,
        val text: String,
        val reason: String,
        val allowAutoOpenPanel: Boolean
    )

    private var webViewRef: WebView? = null
    private var farewellCounter = FarewellChatCounter()
    private var greetingSentFlag = false
    private var farewellSentFlag = false
    private var joinedSessionAtMillis: Long? = null
    private var lastSentMessageNorm = ""
    private var lastSentMessageAtMillis = 0L

    private var classId: String = ""
    private var classTitle: String = "کلاس آنلاین LMS"
    private var joinUrl: String = ""
    private var sourceDateLabel: String = ""
    private var userDisplayName: String = ""
    private var startTimeMillis: Long = 0L
    private var endTimeMillis: Long = 0L

    private var greetingEnabled = true
    private var joinAudioEnabled = true
    private var extraAllowedHost = ""
    private var isManualMode = false
    private var isLateJoin = false

    private val progressState = mutableStateOf(SessionUiProgress())
    private val loadingTitleState = mutableStateOf("در حال آماده‌سازی جلسه...")
    private val loadingDetailState = mutableStateOf("احراز هویت در سامانه LMS")
    private val showLoadingOverlayState = mutableStateOf(true)
    private val showTopProgressState = mutableStateOf(false)
    private val errorState = mutableStateOf<String?>(null)
    private val errorStepState = mutableStateOf<String?>(null)
    private val readyToLoadState = mutableStateOf(false)
    private val currentUrlState = mutableStateOf("")
    private val showAudioRetryState = mutableStateOf(false)
    private val quickCommentsState = mutableStateOf(QuickCommentsDefaults.DEFAULT_COMMENTS)
    private val quickChipStatusesState = mutableStateOf<Map<Int, QuickChipStatus>>(emptyMap())
    private val quickFeedbackState = mutableStateOf<String?>(null)
    private val quickFeedbackIsErrorState = mutableStateOf(false)
    private val isNetworkOfflineState = mutableStateOf(false)

    private var connectivityManager: ConnectivityManager? = null
    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var failedDueToNetwork = false
    private var lastConsoleError = ""
    private var subresourceErrorCount = 0
    private var lastSubresourceError = ""
    private var appliedUserAgent = ""

    private var lastLoadedUrlInFactory = ""
    private var loadStartedMillis = 0L
    private var bbbTimerResetOnFirstUrl = false
    private var bbbEmptyReloadDone = false
    private var offlinePausedSinceMillis = 0L
    private var totalOfflinePausedMillis = 0L
    private var pageFinishedOnce = false
    private var audioAttempts = 0
    private var lastAudioTapMillis = 0L
    private var lastGreetingAttemptMillis = 0L
    private var greetingAttempts = 0
    private var chatSendInFlight = false
    private var chatPanelOpeningInFlight = false
    private var chatPanelAutoOpenedOnce = false
    private val pendingAutoMessages = ArrayDeque<QueuedAutoMessage>()
    private var sessionDetailsDismissInFlight = false
    private var detectedBbbDom = false
    private val isChatOpenState = mutableStateOf(false)
    private val headerCollapsedState = mutableStateOf(false)
    private var lastGreetingSkipLogKey: String = ""
    private var waitingRoomActive = false
    private var waitingSinceMillis = 0L
    private var lastWaitingReloadMillis = 0L
    private var lastWaitingSessionRenewMillis = 0L
    private var waitingSessionRenewInFlight = false
    private var waitingSessionRenewJob: Job? = null
    private var wakeTestRunId: String = ""
    private var wakeTestStartedAtMillis: Long = 0L
    private var wakeTestAudioDone = false
    private var wakeTestModalClosed = false
    private var wakeTestModalSawNone = false
    private var wakeTestGreetingSent = false
    private var wakeTestOutcomeRecorded = false
    private val classEndDetector = ClassEndDetector()
    private var sessionClosedCleanly = false
    private val completedReasonState = mutableStateOf<String?>(null)
    private val waitingStoppedState = mutableStateOf(false)
    private val retryGenerationState = mutableIntStateOf(0)
    private var confirmBeforeQuickComment = true
    private val quickCommentConfirmController = QuickCommentConfirmController()
    private val pendingQuickConfirmState = mutableStateOf<PendingQuickComment?>(null)
    private var greetingSettings = GreetingSettings()
    private var farewellSettings = FarewellSettings()
    private val chatConfirmController = ChatMessageConfirmController()
    private val pendingChatConfirmState = mutableStateOf<PendingChatConfirmation?>(null)

    private fun isWakeTestSession(): Boolean = classId == ClassScheduler.WAKE_TEST_CLASS_ID

    private fun isAnyTestSession(): Boolean = isWakeTestSession() || classId == "ui_lms_testroom"

    private fun logGreetingGuardOnce(key: String, category: LogCategory, message: String) {
        if (lastGreetingSkipLogKey != key) {
            lastGreetingSkipLogKey = key
            logEvent(category, message)
        }
    }

    private fun isBigBlueButtonUrl(url: String): Boolean {
        val lower = url.lowercase()
        return lower.contains("html5client") ||
            lower.contains("/bigbluebutton/") ||
            Regex("https://(vc|bbb|meet|class|online)\\d*\\.ui\\.ac\\.ir/").containsMatchIn(lower)
    }

    private fun isLikelyBbbPage(): Boolean {
        val url = currentUrlState.value.ifBlank { webViewRef?.url.orEmpty() }
        return detectedBbbDom || isBigBlueButtonUrl(url)
    }

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        applyLockScreenWakeFlags()
        ClassAssistantService.cancelAlarmAlert(this)
        registerNetworkMonitor()

        classId = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID).orEmpty()
        classTitle = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE) ?: "کلاس آنلاین LMS"
        joinUrl = intent.getStringExtra(ClassScheduler.EXTRA_JOIN_URL).orEmpty()
        startTimeMillis = intent.getLongExtra(ClassScheduler.EXTRA_START_TIME, 0L)
        endTimeMillis = intent.getLongExtra(ClassScheduler.EXTRA_END_TIME, 0L)
        isManualMode = intent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, false)
        wakeTestRunId = intent.getStringExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID).orEmpty()
        val app = application as LmsAssistantApp
        sourceDateLabel = intent.getStringExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL).orEmpty()
        userDisplayName = intent.getStringExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME)
            ?.takeIf { it.isNotBlank() }
            ?: app.container.userDisplayName.value.orEmpty()
        isLateJoin = resolveIsLateJoin(intent, startTimeMillis, app.container.lmsClient.serverClock)
        farewellCounter = FarewellChatCounter()

        lifecycleScope.launch {
            prepareAndLoadSession(app)
        }

        lifecycleScope.launch {
            app.container.settingsStore.settingsFlow.collect { latest ->
                quickCommentsState.value = latest.quickComments
                confirmBeforeQuickComment = latest.confirmBeforeQuickComment
                greetingSettings = latest.greetingSettings
                farewellSettings = latest.farewellSettings
                if (!isWakeTestSession()) {
                    greetingEnabled = latest.greetingEnabled
                    joinAudioEnabled = latest.joinAudioEnabled
                }
                extraAllowedHost = latest.extraBbbHost
            }
        }

        lifecycleScope.launch {
            val initialSignal = ClassAssistantService.stopSignal.value
            ClassAssistantService.stopSignal.collect { signal ->
                if (signal > initialSignal && !sessionClosedCleanly) {
                    finish()
                }
            }
        }

        setContent {
            UiLmsAssistantTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    val progress by progressState
                    val loadingTitle by loadingTitleState
                    val loadingDetail by loadingDetailState
                    val showLoadingOverlay by showLoadingOverlayState
                    val showTopProgress by showTopProgressState
                    val errorText by errorState
                    val errorStep by errorStepState
                    val completedReason by completedReasonState
                    val isWaitingStopped by waitingStoppedState
                    val retryGeneration by retryGenerationState
                    val readyToLoad by readyToLoadState
                    val currentUrl by currentUrlState
                    val showAudioRetry by showAudioRetryState
                    val quickComments by quickCommentsState
                    val quickChipStatuses by quickChipStatusesState
                    val quickFeedback by quickFeedbackState
                    val quickFeedbackIsError by quickFeedbackIsErrorState
                    val isNetworkOffline by isNetworkOfflineState
                    val isChatOpen by isChatOpenState
                    val isHeaderCollapsed by headerCollapsedState

                    LaunchedEffect(quickFeedback) {
                        if (quickFeedback != null) {
                            delay(3_000L)
                            quickFeedbackState.value = null
                        }
                    }

                    // Active room monitor: confirms real BBB entry, listen-only audio, opens mobile chat once for greeting,
                    // checks for stuck blank/dark screen timeout, and monitors end-of-class trigger.
                    LaunchedEffect(readyToLoad, retryGeneration) {
                        if (!readyToLoad) return@LaunchedEffect
                        while (true) {
                            delay(2_500L)
                            val wv = webViewRef ?: continue
                            if (sessionClosedCleanly || errorState.value != null) continue

                            val activeUrl = currentUrlState.value.ifBlank { wv.url.orEmpty() }
                            val onBbbByUrl = isBigBlueButtonUrl(activeUrl)

                            val inspection = inspectRoom(wv)
                            val serverNow = unifiedNowMillis()
                            val monotonicNow = monotonicNowMillis()
                            when (val endState = classEndDetector.evaluate(
                                inspection = inspection,
                                currentUrl = activeUrl,
                                isNetworkOffline = isNetworkOfflineState.value,
                                nowMillis = monotonicNow
                            )) {
                                is ClassEndState.Confirmed -> {
                                    completeSessionCleanly(endState.reasonFa)
                                    continue
                                }
                                is ClassEndState.Pending -> {
                                    showLoadingOverlayState.value = false
                                    showTopProgressState.value = true
                                    loadingTitleState.value = "در حال تأیید پایان کلاس..."
                                    loadingDetailState.value = endState.reasonFa
                                    continue
                                }
                                ClassEndState.NotEntered,
                                ClassEndState.Active -> Unit
                            }
                            if (inspection.isWaitingForClass) {
                                val enteringWaiting = !waitingRoomActive
                                waitingRoomActive = true
                                if (waitingSinceMillis == 0L) waitingSinceMillis = monotonicNow
                                if (lastWaitingReloadMillis == 0L) lastWaitingReloadMillis = monotonicNow
                                if (lastWaitingSessionRenewMillis == 0L) lastWaitingSessionRenewMillis = monotonicNow
                                loadStartedMillis = 0L
                                bbbTimerResetOnFirstUrl = false
                                bbbEmptyReloadDone = false
                                offlinePausedSinceMillis = 0L
                                totalOfflinePausedMillis = 0L
                                lastConsoleError = ""
                                showLoadingOverlayState.value = false
                                showTopProgressState.value = false
                                val waitedMinutes = ((monotonicNow - waitingSinceMillis).coerceAtLeast(0L) / 60_000L).toInt()
                                if (SessionStage4Rules.shouldStopWaiting(
                                        waitingSinceMillis = waitingSinceMillis,
                                        nowMillis = monotonicNow,
                                        endTimeMillis = endTimeMillis,
                                        serverNowMillis = serverNow
                                    )
                                ) {
                                    stopWaitingGracefully(waitedMinutes)
                                    continue
                                }
                                val waitingLabel = SessionStage4Rules.buildWaitingStatusLabel(waitedMinutes)
                                val labelChanged = progressState.value.entryStatus != SessionStepStatus.PENDING ||
                                    progressState.value.entryLabel != waitingLabel
                                if (labelChanged) {
                                    updateEntryStep(SessionStepStatus.PENDING, waitingLabel)
                                    ClassAssistantService.updateStatus(this@SessionActivity, waitingLabel)
                                }
                                if (enteringWaiting) {
                                    logEvent(LogCategory.SESSION, "$waitingLabel — منتظر باز شدن اتاق کلاس (با بررسی خودکار دوره‌ای).")
                                }
                                // Renew LMS session after 12 minutes of waiting
                                if (!waitingSessionRenewInFlight &&
                                    monotonicNow - lastWaitingSessionRenewMillis >= SessionStage4Rules.WAITING_SESSION_RENEW_MILLIS
                                ) {
                                    waitingSessionRenewInFlight = true
                                    lastWaitingSessionRenewMillis = monotonicNow
                                    waitingSessionRenewJob?.cancel()
                                    waitingSessionRenewJob = lifecycleScope.launch {
                                        try {
                                            val creds = app.container.credentialVault.load()
                                            val prep = app.container.lmsClient.ensureSessionForWebView(creds?.username, creds?.password)
                                            if (prep is WebViewSessionPrepResult.Ready) {
                                                logEvent(LogCategory.SESSION, "نشست LMS در صفحه انتظار تمدید شد.")
                                            }
                                        } finally {
                                            waitingSessionRenewInFlight = false
                                            waitingSessionRenewJob = null
                                        }
                                    }
                                }
                                // Reload every 55s on LMS page, or 90s on BBB guest lobby, using freshest joinUrl from DB
                                val reloadInterval = SessionStage4Rules.waitingReloadIntervalMillis(onBbbByUrl)
                                if (monotonicNow - lastWaitingReloadMillis >= reloadInterval) {
                                    lastWaitingReloadMillis = monotonicNow
                                    val latestFromDb = if (isWakeTestSession() || classId.isBlank()) {
                                        null
                                    } else {
                                        app.container.repository.getSessionById(classId)?.joinUrl
                                    }
                                    val targetReloadUrl = if (!latestFromDb.isNullOrBlank() &&
                                        LmsUrlPolicy.isAllowedSessionUrl(latestFromDb, extraAllowedHost)
                                    ) {
                                        joinUrl = latestFromDb
                                        latestFromDb
                                    } else {
                                        joinUrl
                                    }
                                    if (LmsUrlPolicy.isAllowedSessionUrl(targetReloadUrl, extraAllowedHost)) {
                                        logEvent(LogCategory.SESSION, "بررسی مجدد لینک جلسه در صفحه انتظار...")
                                        wv.loadUrl(targetReloadUrl)
                                    }
                                }
                                continue
                            } else if (waitingRoomActive) {
                                waitingRoomActive = false
                                waitingSinceMillis = 0L
                                lastWaitingReloadMillis = 0L
                                lastWaitingSessionRenewMillis = 0L
                                loadStartedMillis = monotonicNow
                                bbbTimerResetOnFirstUrl = false
                                bbbEmptyReloadDone = false
                                totalOfflinePausedMillis = 0L
                                offlinePausedSinceMillis = if (isNetworkOfflineState.value) monotonicNow else 0L
                                updateEntryStep(SessionStepStatus.IN_PROGRESS)
                            }

                            if (inspection.hasErrorText) {
                                val errSnippet = inspection.errorSnippet.ifBlank { "خطا در بارگذاری صفحه جلسه" }
                                failSession(
                                    step = "ورود به جلسه",
                                    message = errSnippet,
                                    url = activeUrl
                                )
                                continue
                            } else if (inspection.inMeeting) {
                                val wasInMeeting = detectedBbbDom
                                detectedBbbDom = true
                                if (joinedSessionAtMillis == null) {
                                    joinedSessionAtMillis = serverNow
                                    farewellCounter.markSessionJoined(serverNow)
                                }
                                showLoadingOverlayState.value = false
                                showTopProgressState.value = false
                                updateEntryStep(SessionStepStatus.DONE)
                                if (!wasInMeeting) {
                                    ClassAssistantService.updateStatus(
                                        this@SessionActivity,
                                        "وارد کلاس شدی • تنها شنونده"
                                    )
                                }
                            } else if (onBbbByUrl && (pageFinishedOnce || inspection.hasAppRoot || inspection.childCount > 0 || inspection.bodyTextLen > 0)) {
                                // Never hide the live BigBlueButton WebView behind an opaque dark screen while html5client boots
                                showLoadingOverlayState.value = false
                                showTopProgressState.value = true
                                if (inspection.hasBbbLoading) {
                                    loadingTitleState.value = "در حال بارگذاری بیگ‌بلوباتن..."
                                    loadingDetailState.value = inspection.pageTitle.ifBlank { "منتظر اسلاید، کاربران و چت" }
                                } else if (inspection.visibleSnippet.isNotBlank()) {
                                    loadingTitleState.value = "آماده‌سازی اتاق..."
                                    loadingDetailState.value = inspection.visibleSnippet.take(60)
                                }
                            } else if (!onBbbByUrl && pageFinishedOnce && inspection.bodyTextLen > 40) {
                                // Show non-BBB LMS page (e.g. redirect/room launcher) so user can interact natively
                                showLoadingOverlayState.value = false
                                showTopProgressState.value = false
                            }

                            val effectiveLoadElapsed = SessionStage4Rules.effectiveElapsedMillis(
                                startedAtMillis = loadStartedMillis,
                                nowMillis = monotonicNow,
                                totalPausedMillis = totalOfflinePausedMillis,
                                pausedSinceMillis = offlinePausedSinceMillis
                            )
                            if (!isNetworkOfflineState.value &&
                                !inspection.inMeeting &&
                                SessionStage4Rules.shouldReloadEmptyInteractiveBbb(
                                    effectiveElapsedMillis = effectiveLoadElapsed,
                                    readyState = inspection.readyState,
                                    childCount = inspection.childCount,
                                    alreadyReloaded = bbbEmptyReloadDone
                                )
                            ) {
                                bbbEmptyReloadDone = true
                                logEvent(LogCategory.SESSION, "صفحه بیگ‌بلوباتن پس از ۳۰ ثانیه در وضعیت interactive خالی ماند؛ یک‌بار بارگذاری مجدد انجام می‌شود.")
                                wv.reload()
                                continue
                            }

                            if (!isNetworkOfflineState.value &&
                                !inspection.inMeeting &&
                                loadStartedMillis > 0L &&
                                effectiveLoadElapsed >= SessionStage4Rules.BBB_LOADING_TIMEOUT_MILLIS
                            ) {
                                val uaMajor = Regex("Chrome/(\\d+)\\.").find(appliedUserAgent)?.groupValues?.getOrNull(1) ?: "?"
                                val diagLine = buildString {
                                    append("وضعیت DOM: ${inspection.readyState.ifBlank { "نامشخص" }}")
                                    append(" | ریشه: ${if (inspection.hasAppRoot) "بله" else "خیر"}")
                                    append(" | عناصر: ${inspection.childCount}")
                                    append(" | متن: ${inspection.bodyTextLen}")
                                    append(" | UA: Chrome/$uaMajor")
                                    if (inspection.pageTitle.isNotBlank()) append(" | عنوان: ${inspection.pageTitle}")
                                    if (subresourceErrorCount > 0) append(" | خطای منبع: $subresourceErrorCount ($lastSubresourceError)")
                                    if (lastConsoleError.isNotBlank()) append(" | کنسول: $lastConsoleError")
                                    if (inspection.visibleSnippet.isNotBlank()) append(" | متن صفحه: ${inspection.visibleSnippet.take(80)}")
                                }
                                val headline = if (inspection.bodyTextLen == 0 && inspection.childCount == 0) {
                                    "صفحه جلسه پس از ۸۰ ثانیه خالی ماند.\n$diagLine"
                                } else {
                                    "رابط اتاق بیگ‌بلوباتن کامل بارگذاری نشد.\n$diagLine"
                                }
                                failSession(
                                    step = "بارگذاری صفحه بیگ‌بلوباتن",
                                    message = headline,
                                    url = activeUrl
                                )
                                continue
                            }

                            if (isWakeTestSession() && !wakeTestOutcomeRecorded) {
                                val greetingExhausted = !wakeTestGreetingSent &&
                                    !chatSendInFlight &&
                                    greetingAttempts >= SessionStage4Rules.MAX_GREETING_ATTEMPTS &&
                                    monotonicNow - lastGreetingAttemptMillis >= 8_000L
                                val audioExhausted = !wakeTestAudioDone &&
                                    progressState.value.audioStatus == SessionStepStatus.FAILED &&
                                    audioAttempts >= SessionStage4Rules.MAX_AUDIO_CLICK_ATTEMPTS
                                if (SessionStage4Rules.shouldRecordWakeTestTimeoutFailure(
                                        startedAtMillis = wakeTestStartedAtMillis,
                                        nowMillis = monotonicNow,
                                        greetingAttemptsExhausted = greetingExhausted,
                                        audioAttemptsExhausted = audioExhausted
                                    )
                                ) {
                                    wakeTestOutcomeRecorded = true
                                    val detail = if (greetingExhausted || audioExhausted) {
                                        "حداکثر تلاش‌ها برای تکمیل تست به پایان رسید (صوت: ${if (wakeTestAudioDone) "وصل" else "ناقص"} | سلام: ${if (wakeTestGreetingSent) "ارسال شد" else "ارسال نشد"})."
                                    } else {
                                        "زمان مجاز تست (۶۵ ثانیه) به پایان رسید (صوت: ${if (wakeTestAudioDone) "وصل" else "ناقص"} | سلام: ${if (wakeTestGreetingSent) "ارسال شد" else "ارسال نشد"})."
                                    }
                                    ClassScheduler.tryRecordWakeTestOutcome(
                                        context = this@SessionActivity,
                                        runId = wakeTestRunId,
                                        status = WakeTestStatus.FAILED,
                                        detailFa = detail
                                    )
                                    logEvent(LogCategory.ERROR, "نتیجه تست بیدار شدن: $detail")
                                    failSession(
                                        step = "مهلت تست بیدار شدن",
                                        message = detail,
                                        url = activeUrl
                                    )
                                    continue
                                }
                            }

                            if (!detectedBbbDom && !onBbbByUrl) continue

                            // --- Audio Watchdog (confirmed listen-only, NO refresh on silence) ---
                            updateAudioFromInspection(wv, inspection)

                            // --- Close «جزئیات جلسه» strictly after entering & joining audio (or if audio disabled/failed), verify closure, and re-close if it reappears ---
                            val audioReadyForModalDismiss = inspection.audioState == "connected_listen_only" ||
                                progressState.value.audioStatus == SessionStepStatus.DONE ||
                                !joinAudioEnabled ||
                                progressState.value.audioStatus == SessionStepStatus.FAILED
                            if (inspection.inMeeting && audioReadyForModalDismiss && inspection.sessionDetailsOpen && !sessionDetailsDismissInFlight) {
                                dismissSessionDetailsAndVerify(wv)
                            } else if (inspection.inMeeting && audioReadyForModalDismiss && !inspection.sessionDetailsOpen &&
                                isWakeTestSession() && !wakeTestModalClosed && !wakeTestModalSawNone
                            ) {
                                wakeTestModalSawNone = true
                                maybeRecordWakeTestSuccess()
                            }

                            // --- Chat observer & greeting evaluation (one-time auto-open respects user closing chat) ---
                            if (inspection.inMeeting) {
                                if (isChatOpenState.value != inspection.chatInputVisible) {
                                    isChatOpenState.value = inspection.chatInputVisible
                                }
                                val effectiveGreetingSettings = if (greetingEnabled) {
                                    greetingSettings
                                } else {
                                    greetingSettings.copy(mode = ChatMessageMode.OFF)
                                }
                                val needChatForFarewell = !isWakeTestSession() &&
                                    farewellSettings.mode != ChatMessageMode.OFF &&
                                    !farewellSentFlag &&
                                    !farewellCounter.isFarewellSent()
                                val needChatForGreeting = (isWakeTestSession() && !greetingSentFlag) ||
                                    (effectiveGreetingSettings.mode != ChatMessageMode.OFF && !greetingSentFlag)

                                val serverClock = app.container.lmsClient.serverClock
                                if (!isWakeTestSession() && startTimeMillis > 0L && serverClock.isSynced()) {
                                    isLateJoin = OngoingSessionPolicy.isLateJoin(startTimeMillis, serverNow)
                                }

                                val canSendGreetingNow = SessionStage4Rules.canAttemptGreeting(
                                    alreadySent = greetingSentFlag,
                                    chatSendInFlight = chatSendInFlight,
                                    modalBlocking = inspection.modalBlocking,
                                    audioReady = audioReadyForModalDismiss,
                                    greetingAttempts = greetingAttempts,
                                    lastAttemptMillis = lastGreetingAttemptMillis,
                                    nowMillis = monotonicNow,
                                    chatPanelOpeningInFlight = chatPanelOpeningInFlight,
                                    sessionDetailsDismissInFlight = sessionDetailsDismissInFlight
                                )

                                val greetingAction: TimeAwareChatAction? =
                                    if (!isWakeTestSession() && !greetingSentFlag && !chatSendInFlight) {
                                        ChatTimePolicy.evaluateGreeting(
                                            session = buildSessionSnapshot(),
                                            settings = effectiveGreetingSettings,
                                            serverClock = serverClock,
                                            alreadySent = greetingSentFlag
                                        )
                                    } else null

                                val willAutoSendGreetingThisTick = SessionStage4Rules.willAutoSendGreeting(
                                    canSendGreetingNow = canSendGreetingNow,
                                    isWakeTest = isWakeTestSession(),
                                    greetingAction = greetingAction
                                )

                                if (greetingSettings.mode != ChatMessageMode.OFF && !greetingEnabled) {
                                    logGreetingGuardOnce(
                                        "greeting_global_off",
                                        LogCategory.MESSAGE,
                                        "ارسال سلام انجام نشد: کلید کلی پیام‌های خودکار خاموش است"
                                    )
                                }
                                val wantsAutoGreeting = (isWakeTestSession() && !greetingSentFlag && !chatSendInFlight) ||
                                    greetingAction is TimeAwareChatAction.AutoSend
                                val inGreetingCooldown = lastGreetingAttemptMillis > 0L &&
                                    monotonicNow - lastGreetingAttemptMillis < SessionStage4Rules.GREETING_MIN_INTERVAL_MILLIS
                                if (wantsAutoGreeting) {
                                    if (!canSendGreetingNow && !inGreetingCooldown) {
                                        val guardReason = when {
                                            inspection.modalBlocking -> "modal_blocking"
                                            inspection.sessionDetailsOpen -> "session_details_open"
                                            !audioReadyForModalDismiss -> "audio_not_ready"
                                            sessionDetailsDismissInFlight -> "session_details_dismiss_in_flight"
                                            chatPanelOpeningInFlight -> "chat_panel_opening_in_flight"
                                            greetingAttempts >= SessionStage4Rules.MAX_GREETING_ATTEMPTS -> "greeting_attempts_exhausted"
                                            else -> "guard_blocked"
                                        }
                                        logGreetingGuardOnce(
                                            "greeting_guard_$guardReason",
                                            LogCategory.SESSION,
                                            "ارسال سلام فعلاً مسدود است: $guardReason"
                                        )
                                    } else if (canSendGreetingNow) {
                                        lastGreetingSkipLogKey = ""
                                    }
                                }

                                if (inspection.chatInputVisible) {
                                    if (!inspection.modalBlocking && audioReadyForModalDismiss) {
                                        chatPanelAutoOpenedOnce = true
                                    }
                                    wv.evaluateJavascript(
                                        BbbAutomationScripts.buildInstallChatObserverJs(resolveCurrentUserDisplayName(app)),
                                        null
                                    )
                                } else if (!willAutoSendGreetingThisTick && SessionStage4Rules.shouldAutoOpenChatPanel(
                                        alreadyAutoOpenedOnce = chatPanelAutoOpenedOnce,
                                        chatInputVisible = inspection.chatInputVisible,
                                        chatSendInFlight = chatSendInFlight,
                                        audioReadyForModalDismiss = audioReadyForModalDismiss,
                                        needPanelForGreetingOrFarewell = needChatForGreeting || needChatForFarewell,
                                        modalBlocking = inspection.modalBlocking,
                                        chatPanelOpeningInFlight = chatPanelOpeningInFlight,
                                        sessionDetailsDismissInFlight = sessionDetailsDismissInFlight
                                    )
                                ) {
                                    chatPanelOpeningInFlight = true
                                    lifecycleScope.launch {
                                        try {
                                            if (webViewRef === wv) {
                                                val openStatus = ensureMobileChatPanelOpenDetailed(
                                                    wv,
                                                    markAutoOpenedOnSuccess = true,
                                                    alreadyReserved = true
                                                )
                                                if (openStatus == "ready") {
                                                    isChatOpenState.value = true
                                                }
                                            }
                                        } finally {
                                            chatPanelOpeningInFlight = false
                                        }
                                    }
                                }

                                if (isWakeTestSession()) {
                                    if (canSendGreetingNow) {
                                        lastGreetingAttemptMillis = monotonicNow
                                        greetingAttempts++
                                        sendAutoMessageWithPanelOpen(
                                            kind = ActiveMessageKind.GREETING,
                                            text = greetingSettings.sanitizedMessageText,
                                            reason = "تست بیدار شدن",
                                            allowAutoOpenPanel = !chatPanelAutoOpenedOnce
                                        )
                                    }
                                } else if (!greetingSentFlag && !chatSendInFlight) {
                                    when (val action = greetingAction) {
                                        is TimeAwareChatAction.AutoSend -> {
                                            if (canSendGreetingNow) {
                                                lastGreetingAttemptMillis = monotonicNow
                                                greetingAttempts++
                                                sendAutoMessageWithPanelOpen(
                                                    kind = ActiveMessageKind.GREETING,
                                                    text = action.text,
                                                    reason = action.reason,
                                                    allowAutoOpenPanel = !chatPanelAutoOpenedOnce
                                                )
                                            }
                                        }
                                        is TimeAwareChatAction.RequestConfirmation -> {
                                            if (audioReadyForModalDismiss && !inspection.modalBlocking) {
                                                chatConfirmController.request(
                                                    kind = ConfirmMessageKind.GREETING,
                                                    eventKey = "greeting|$classId",
                                                    rawText = action.text,
                                                    reason = action.reason,
                                                    alreadySent = greetingSentFlag,
                                                    sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                                )
                                                pendingChatConfirmState.value = chatConfirmController.pending
                                            } else {
                                                logGreetingGuardOnce(
                                                    "greeting_confirm_blocked",
                                                    LogCategory.SESSION,
                                                    "نمایش تأیید سلام فعلاً مسدود است: modal_blocking=${inspection.modalBlocking}, audioReady=$audioReadyForModalDismiss"
                                                )
                                            }
                                        }
                                        is TimeAwareChatAction.Suppressed,
                                        is TimeAwareChatAction.DuplicateBlocked -> {
                                            val reason = when (action) {
                                                is TimeAwareChatAction.Suppressed -> action.reason
                                                is TimeAwareChatAction.DuplicateBlocked -> action.reason
                                                else -> ""
                                            }
                                            if (reason.isNotBlank()) {
                                                logGreetingGuardOnce(
                                                    "greeting_suppressed_$reason",
                                                    LogCategory.MESSAGE,
                                                    "ارسال سلام انجام نشد: $reason"
                                                )
                                            }
                                        }
                                        null -> Unit
                                    }
                                }
                            }
                        }
                    }

                    DisposableEffect(Unit) {
                        onDispose {
                            destroyWebViewSafely(webViewRef)
                            webViewRef = null
                        }
                    }

                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.background)
                    ) {
                        SessionHeader(
                            classTitle = classTitle,
                            isManualMode = isManualMode,
                            progress = progress,
                            showAudioRetry = showAudioRetry && errorText == null && completedReason == null,
                            onRetryAudio = { retryListenOnlyAudioNow() },
                            onStop = {
                                ClassAssistantService.stop(this@SessionActivity)
                                finish()
                            },
                            showRoomActions = progress.entryStatus == SessionStepStatus.DONE &&
                                errorText == null &&
                                completedReason == null,
                            onOpenChat = { openBbbChatNow() },
                            onFitSlide = { fitBbbSlideNow(userTriggered = true) },
                            isCollapsed = isHeaderCollapsed,
                            onToggleCollapse = { headerCollapsedState.value = !headerCollapsedState.value },
                            showFitSlideButton = false,
                            isChatOpen = isChatOpen
                        )

                        if (isNetworkOffline && completedReason == null) {
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = "اتصال اینترنت قطع شد — منتظر بازگشت شبکه...",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                                )
                            }
                        }

                        if (completedReason != null) {
                            if (isWaitingStopped) {
                                SessionCompletedOverlay(
                                    reasonText = completedReason.orEmpty(),
                                    titleText = "انتظار متوقف شد",
                                    subtitleText = "برای بررسی مجدد کلاس روی «تلاش مجدد» بزنید.",
                                    onRetry = {
                                        retryWaitingSession(app)
                                    }
                                )
                            } else {
                                SessionCompletedOverlay(
                                    reasonText = completedReason.orEmpty()
                                )
                            }
                        } else if (errorText != null) {
                            SessionErrorOverlay(
                                errorStep = errorStep,
                                errorMessage = errorText.orEmpty(),
                                currentUrl = BbbWebViewConfig.redactSensitiveUrl(currentUrl),
                                onRetry = {
                                    lifecycleScope.launch {
                                        prepareAndLoadSession(app)
                                    }
                                }
                            )
                        } else {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .background(MaterialTheme.colorScheme.background)
                            ) {
                                AndroidView(
                                    modifier = Modifier.fillMaxSize(),
                                    factory = { ctx ->
                                        WebView(ctx).apply {
                                            setBackgroundColor(AndroidColor.WHITE)
                                            configureSecureWebView(this)
                                            webViewRef = this
                                            if (readyToLoadState.value &&
                                                LmsUrlPolicy.isAllowedSessionUrl(joinUrl, extraAllowedHost) &&
                                                lastLoadedUrlInFactory != joinUrl
                                            ) {
                                                lastLoadedUrlInFactory = joinUrl
                                                loadStartedMillis = monotonicNowMillis()
                                                totalOfflinePausedMillis = 0L
                                                offlinePausedSinceMillis = if (isNetworkOfflineState.value) loadStartedMillis else 0L
                                                loadUrl(joinUrl)
                                            }
                                        }
                                    },
                                    update = { wv ->
                                        if (readyToLoad &&
                                            lastLoadedUrlInFactory.isEmpty() &&
                                            LmsUrlPolicy.isAllowedSessionUrl(joinUrl, extraAllowedHost)
                                        ) {
                                            lastLoadedUrlInFactory = joinUrl
                                            loadStartedMillis = monotonicNowMillis()
                                            totalOfflinePausedMillis = 0L
                                            offlinePausedSinceMillis = if (isNetworkOfflineState.value) loadStartedMillis else 0L
                                            wv.loadUrl(joinUrl)
                                        }
                                    }
                                )

                                if (showLoadingOverlay) {
                                    SessionLoadingOverlay(
                                        stageTitle = loadingTitle,
                                        detailText = loadingDetail
                                    )
                                } else if (showTopProgress) {
                                    SessionTopLoadingBar(
                                        stageTitle = loadingTitle,
                                        detailText = loadingDetail
                                    )
                                }
                            }

                            val pendingChatConfirm by pendingChatConfirmState
                            val activeChatConfirm = pendingChatConfirm
                            val pendingConfirmForBar by pendingQuickConfirmState
                            val isQuickDialogOpen = pendingConfirmForBar != null
                            LaunchedEffect(activeChatConfirm?.eventKey, isQuickDialogOpen) {
                                val currentKey = activeChatConfirm?.eventKey ?: return@LaunchedEffect
                                if (isQuickDialogOpen) return@LaunchedEffect
                                while (pendingChatConfirmState.value?.eventKey == currentKey &&
                                    pendingQuickConfirmState.value == null &&
                                    completedReason == null && !sessionClosedCleanly
                                ) {
                                    delay(1_000L)
                                    if (pendingQuickConfirmState.value != null) break
                                    when (val tick = chatConfirmController.tickOneSecond(
                                        sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                    )) {
                                        is ChatConfirmationAction.Show -> pendingChatConfirmState.value = tick.pending
                                        is ChatConfirmationAction.Dismissed -> {
                                            pendingChatConfirmState.value = chatConfirmController.pending
                                            if (tick.kind == ConfirmMessageKind.GREETING) {
                                                progressState.value = progressState.value.copy(
                                                    greetingStatus = SessionStepStatus.DISABLED,
                                                    greetingLabel = "سلام ارسال نشد (پایان زمان)"
                                                )
                                            } else if (tick.kind == ConfirmMessageKind.FAREWELL) {
                                                farewellCounter.onConfirmationDeclined()
                                            }
                                            logEvent(
                                                LogCategory.MESSAGE,
                                                "پنجره تأیید «${tick.kind.labelFa}» به پایان رسید؛ پیامی ارسال نشد."
                                            )
                                            break
                                        }
                                        else -> {
                                            pendingChatConfirmState.value = chatConfirmController.pending
                                            break
                                        }
                                    }
                                }
                            }
                            if (activeChatConfirm != null && pendingConfirmForBar == null && completedReason == null && !sessionClosedCleanly) {
                                QuickConfirmationBar(
                                    pending = activeChatConfirm,
                                    onSendClick = {
                                        val action = chatConfirmController.onSend(
                                            sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                        )
                                        pendingChatConfirmState.value = chatConfirmController.pending
                                        if (action is ChatConfirmationAction.SendOnce) {
                                            dispatchConfirmedChatMessage(action)
                                        }
                                    },
                                    onCancelClick = {
                                        val action = chatConfirmController.onCancel()
                                        pendingChatConfirmState.value = chatConfirmController.pending
                                        if (action is ChatConfirmationAction.Dismissed) {
                                            if (action.kind == ConfirmMessageKind.GREETING) {
                                                progressState.value = progressState.value.copy(
                                                    greetingStatus = SessionStepStatus.DISABLED,
                                                    greetingLabel = "سلام ارسال نشد (انتخاب شما)"
                                                )
                                            } else if (action.kind == ConfirmMessageKind.FAREWELL) {
                                                farewellCounter.onConfirmationDeclined()
                                            }
                                        }
                                        logEvent(LogCategory.MESSAGE, "تأیید پیام لغو شد؛ پیامی ارسال نشد.")
                                    }
                                )
                            }

                            SessionQuickCommentsBar(
                                comments = quickComments,
                                chipStatuses = quickChipStatuses,
                                feedbackText = quickFeedback,
                                feedbackIsError = quickFeedbackIsError,
                                onChipClick = { idx, comment ->
                                    when (val action = quickCommentConfirmController.onChipClicked(
                                        chipIndex = idx,
                                        rawText = comment,
                                        confirmEnabled = confirmBeforeQuickComment,
                                        sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                    )) {
                                        is QuickCommentAction.SendNow -> sendQuickComment(action.chipIndex, action.text)
                                        is QuickCommentAction.ShowConfirm -> pendingQuickConfirmState.value = action.pending
                                        QuickCommentAction.Ignore -> Unit
                                    }
                                }
                            )
                        }
                    }

                    val pendingConfirm by pendingQuickConfirmState
                    val activeConfirm = pendingConfirm
                    if (activeConfirm != null && completedReason == null && !sessionClosedCleanly) {
                        NimkatAlertDialog(
                            title = "تأیید ارسال کامنت",
                            icon = Icons.AutoMirrored.Filled.Send,
                            onDismissRequest = {
                                quickCommentConfirmController.onCancel()
                                pendingQuickConfirmState.value = null
                            },
                            confirmText = "ارسال",
                            onConfirm = {
                                val action = quickCommentConfirmController.onConfirm(
                                    sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                )
                                pendingQuickConfirmState.value = null
                                if (action is QuickCommentAction.SendNow) {
                                    sendQuickComment(action.chipIndex, action.text)
                                }
                            },
                            confirmModifier = Modifier.testTag("quick_comment_confirm_send"),
                            dismissModifier = Modifier.testTag("quick_comment_confirm_cancel"),
                            modifier = Modifier.testTag("quick_comment_confirm_dialog"),
                            text = {
                                Column {
                                    Text(
                                        text = "آیا این پیام در چت کلاس ارسال شود؟",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                        shape = RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 10.dp)
                                    ) {
                                        Text(
                                            text = "«${activeConfirm.text}»",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    private fun applyLockScreenWakeFlags() {
        // Wake screen and show classroom directly over lock screen without unlocking the phone
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        ClassAssistantService.cancelAlarmAlert(this)
        webViewRef?.onResume()
        webViewRef?.resumeTimers()
    }

    override fun onPause() {
        webViewRef?.onPause()
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyLockScreenWakeFlags()
        ClassAssistantService.cancelAlarmAlert(this)
        val newClassId = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_ID).orEmpty()
        val newJoinUrl = intent.getStringExtra(ClassScheduler.EXTRA_JOIN_URL).orEmpty()
        val newSourceDate = intent.getStringExtra(ClassScheduler.EXTRA_SOURCE_DATE_LABEL).orEmpty()
        val newUserName = intent.getStringExtra(ClassScheduler.EXTRA_USER_DISPLAY_NAME).orEmpty()
        if (newJoinUrl.isBlank()) return
        val app = application as LmsAssistantApp
        // Inside BBB (even if joinfuture changed to joinfast) or identical intent: never reload the room
        if (!SessionStage4Rules.shouldReloadOnNewIntent(
                currentClassId = classId,
                currentJoinUrl = joinUrl,
                newClassId = newClassId,
                newJoinUrl = newJoinUrl,
                isCurrentlyInsideBbb = isLikelyBbbPage()
            )
        ) {
            if (newClassId == classId) {
                if (newJoinUrl != joinUrl) joinUrl = newJoinUrl
                if (newSourceDate.isNotBlank()) sourceDateLabel = newSourceDate
                if (newUserName.isNotBlank()) userDisplayName = newUserName
            }
            return
        }

        classId = newClassId
        classTitle = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE) ?: "کلاس آنلاین LMS"
        joinUrl = newJoinUrl
        sourceDateLabel = newSourceDate
        userDisplayName = newUserName.ifBlank { app.container.userDisplayName.value.orEmpty() }
        startTimeMillis = intent.getLongExtra(ClassScheduler.EXTRA_START_TIME, 0L)
        endTimeMillis = intent.getLongExtra(ClassScheduler.EXTRA_END_TIME, 0L)
        isManualMode = intent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, false)
        wakeTestRunId = intent.getStringExtra(ClassScheduler.EXTRA_WAKE_TEST_RUN_ID).orEmpty()
        isLateJoin = resolveIsLateJoin(intent, startTimeMillis, app.container.lmsClient.serverClock)
        farewellCounter = FarewellChatCounter()
        greetingSentFlag = false
        farewellSentFlag = false
        greetingAttempts = 0
        chatPanelOpeningInFlight = false
        chatPanelAutoOpenedOnce = false
        isChatOpenState.value = false
        lastGreetingSkipLogKey = ""
        bbbTimerResetOnFirstUrl = false
        bbbEmptyReloadDone = false
        offlinePausedSinceMillis = 0L
        totalOfflinePausedMillis = 0L
        wakeTestStartedAtMillis = 0L
        joinedSessionAtMillis = null
        lastSentMessageNorm = ""
        lastSentMessageAtMillis = 0L
        waitingSessionRenewJob?.cancel()
        waitingSessionRenewJob = null
        waitingSessionRenewInFlight = false
        classEndDetector.reset()
        sessionClosedCleanly = false
        waitingStoppedState.value = false
        completedReasonState.value = null
        pendingAutoMessages.clear()
        chatConfirmController.reset()
        pendingChatConfirmState.value = null
        lifecycleScope.launch {
            prepareAndLoadSession(app)
        }
    }

    private fun resolveIsLateJoin(
        sourceIntent: Intent,
        classStartMillis: Long,
        serverClock: com.example.domain.ServerClock
    ): Boolean {
        if (isWakeTestSession()) return false
        val serverNow = serverClock.adjustedNowMillis()
        if (classStartMillis > 0L && serverClock.isSynced()) {
            return OngoingSessionPolicy.isLateJoin(classStartMillis, serverNow)
        }
        return sourceIntent.getBooleanExtra(ClassScheduler.EXTRA_LATE_JOIN, false) ||
            OngoingSessionPolicy.isLateJoin(classStartMillis, serverNow)
    }

    override fun onDestroy() {
        if (isFinishing &&
            isWakeTestSession() &&
            !sessionClosedCleanly &&
            !wakeTestOutcomeRecorded &&
            ClassScheduler.wakeTestFlow.value.status == WakeTestStatus.FIRED
        ) {
            wakeTestOutcomeRecorded = true
            val detail = buildString {
                append("تست قبل از تکمیل همه مراحل بسته شد (صوت: ")
                append(if (wakeTestAudioDone) "وصل" else "ناقص")
                append(" | جزئیات جلسه: ")
                append(
                    when {
                        wakeTestModalClosed -> "بسته شد"
                        wakeTestModalSawNone -> "ظاهر نشد"
                        else -> "بررسی نشد"
                    }
                )
                append(" | سلام: ")
                append(if (wakeTestGreetingSent) "ارسال شد" else "ارسال نشد")
                append(").")
            }
            ClassScheduler.tryRecordWakeTestOutcome(
                context = this,
                runId = wakeTestRunId,
                status = WakeTestStatus.FAILED,
                detailFa = detail
            )
            val app = applicationContext as? LmsAssistantApp
            val title = classTitle
            CoroutineScope(Dispatchers.IO).launch {
                app?.container?.repository?.log(LogCategory.ERROR, "نتیجه تست بیدار شدن: $detail", classTitle = title)
            }
        }
        waitingSessionRenewJob?.cancel()
        waitingSessionRenewJob = null
        waitingSessionRenewInFlight = false
        unregisterNetworkMonitor()
        destroyWebViewSafely(webViewRef)
        webViewRef = null
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        super.onDestroy()
    }

    private fun destroyWebViewSafely(wv: WebView?) {
        if (wv == null) return
        runCatching {
            wv.stopLoading()
            wv.webChromeClient = null
            wv.webViewClient = WebViewClient()
            wv.removeJavascriptInterface("AndroidBbbBridge")
            (wv.parent as? ViewGroup)?.removeView(wv)
            wv.destroy()
        }
    }

    private fun registerNetworkMonitor() {
        val cm = getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        connectivityManager = cm
        val activeCaps = cm.getNetworkCapabilities(cm.activeNetwork)
        val currentlyConnected = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
        isNetworkOfflineState.value = !currentlyConnected
        offlinePausedSinceMillis = if (!currentlyConnected) monotonicNowMillis() else 0L

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread {
                    val wasOffline = isNetworkOfflineState.value
                    isNetworkOfflineState.value = false
                    if (offlinePausedSinceMillis > 0L) {
                        totalOfflinePausedMillis += (monotonicNowMillis() - offlinePausedSinceMillis).coerceAtLeast(0L)
                        offlinePausedSinceMillis = 0L
                    }
                    if (wasOffline) {
                        logEvent(LogCategory.SESSION, "اتصال اینترنت برقرار شد؛ در حال بررسی جلسه و صوت تنها شنونده...")
                        audioAttempts = 0
                        lastAudioTapMillis = 0L
                        showAudioRetryState.value = false
                        if (failedDueToNetwork && errorState.value != null) {
                            failedDueToNetwork = false
                            val app = application as LmsAssistantApp
                            lifecycleScope.launch {
                                prepareAndLoadSession(app)
                            }
                        }
                    }
                }
            }

            override fun onLost(network: Network) {
                runOnUiThread {
                    val active = connectivityManager?.getNetworkCapabilities(connectivityManager?.activeNetwork)
                    val stillOnline = active?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
                    if (!stillOnline) {
                        if (offlinePausedSinceMillis == 0L) {
                            offlinePausedSinceMillis = monotonicNowMillis()
                        }
                        isNetworkOfflineState.value = true
                        logEvent(LogCategory.ERROR, "اتصال اینترنت قطع شد؛ منتظر بازگشت شبکه (بدون خروج از کلاس).")
                        ClassAssistantService.updateStatus(
                            this@SessionActivity,
                            "قطع اینترنت • منتظر بازگشت شبکه..."
                        )
                    }
                }
            }
        }
        networkCallback = cb
        runCatching { cm.registerDefaultNetworkCallback(cb) }
    }

    private fun unregisterNetworkMonitor() {
        val cb = networkCallback ?: return
        runCatching { connectivityManager?.unregisterNetworkCallback(cb) }
        networkCallback = null
        connectivityManager = null
    }

    private suspend fun inspectRoom(wv: WebView): BbbRoomInspection {
        if (webViewRef !== wv) return BbbRoomInspection()
        val deferred = CompletableDeferred<BbbRoomInspection>()
        runCatching {
            wv.evaluateJavascript(BbbAutomationScripts.INSPECT_BBB_ROOM_JS) { raw ->
                val unescaped = runCatching {
                    JSONTokener(raw ?: "\"\"").nextValue() as? String
                }.getOrNull()
                deferred.complete(BbbRoomInspection.fromJson(unescaped))
            }
        }.onFailure {
            deferred.complete(BbbRoomInspection())
        }
        return withTimeoutOrNull(3_000L) { deferred.await() } ?: BbbRoomInspection()
    }

    private suspend fun evalJsString(wv: WebView, script: String): String {
        if (webViewRef !== wv) return ""
        val deferred = CompletableDeferred<String>()
        runCatching {
            wv.evaluateJavascript(script) { raw ->
                val clean = raw?.trim('"').orEmpty()
                deferred.complete(clean)
            }
        }.onFailure {
            deferred.complete("")
        }
        return withTimeoutOrNull(3_000L) { deferred.await() }.orEmpty()
    }

    private fun updateEntryStep(status: SessionStepStatus, customLabel: String? = null) {
        progressState.value = progressState.value.copy(
            entryStatus = status,
            entryLabel = customLabel ?: SessionUiProgress.buildEntryLabel(status)
        )
    }

    private fun updateAudioStep(status: SessionStepStatus) {
        progressState.value = progressState.value.copy(
            audioStatus = status,
            audioLabel = SessionUiProgress.buildAudioLabel(status, joinAudioEnabled)
        )
    }

    private fun updateGreetingStep(status: SessionStepStatus) {
        progressState.value = progressState.value.copy(
            greetingStatus = status,
            greetingLabel = SessionUiProgress.buildGreetingLabel(status, greetingEnabled)
        )
    }

    private fun updateAudioFromInspection(wv: WebView, inspection: BbbRoomInspection) {
        if (!joinAudioEnabled) {
            updateAudioStep(SessionStepStatus.DISABLED)
            showAudioRetryState.value = false
            return
        }
        if (inspection.audioState == "connected_listen_only") {
            audioAttempts = 0
            showAudioRetryState.value = false
            if (progressState.value.audioStatus != SessionStepStatus.DONE) {
                updateAudioStep(SessionStepStatus.DONE)
                logEvent(LogCategory.SESSION, "اتصال صوت تنها شنونده تأیید شد.")
            }
            if (isWakeTestSession()) {
                wakeTestAudioDone = true
                maybeRecordWakeTestSuccess()
            }
            return
        }

        if (inspection.audioState == "connecting") {
            showAudioRetryState.value = false
            if (progressState.value.audioStatus != SessionStepStatus.IN_PROGRESS) {
                updateAudioStep(SessionStepStatus.IN_PROGRESS)
            }
            return
        }

        val now = monotonicNowMillis()
        if (audioAttempts >= SessionStage4Rules.MAX_AUDIO_CLICK_ATTEMPTS) {
            updateAudioStep(SessionStepStatus.FAILED)
            showAudioRetryState.value = true
            return
        }
        if (!SessionStage4Rules.shouldClickAudio(
                audioState = inspection.audioState,
                audioAttempts = audioAttempts,
                lastAudioTapMillis = lastAudioTapMillis,
                nowMillis = now
            )
        ) {
            return
        }

        updateAudioStep(SessionStepStatus.IN_PROGRESS)
        audioAttempts++
        lastAudioTapMillis = now

        wv.evaluateJavascript(BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS) { raw ->
            when (raw?.trim('"').orEmpty()) {
                "already_connected" -> {
                    audioAttempts = 0
                    showAudioRetryState.value = false
                    updateAudioStep(SessionStepStatus.DONE)
                    if (isWakeTestSession()) {
                        wakeTestAudioDone = true
                        maybeRecordWakeTestSuccess()
                    }
                }
                "connecting" -> {
                    showAudioRetryState.value = false
                    updateAudioStep(SessionStepStatus.IN_PROGRESS)
                }
                "clicked_listen_only" -> {
                    logEvent(LogCategory.SESSION, "گزینه «تنها شنونده» زده شد؛ در حال تأیید اتصال...")
                }
                "clicked_join_audio" -> {
                    logEvent(LogCategory.SESSION, "دکمه «پیوستن به صوت جلسه» زده شد (بدون رفرش).")
                }
            }
        }
    }

    private fun retryListenOnlyAudioNow() {
        val wv = webViewRef ?: return
        audioAttempts = 0
        lastAudioTapMillis = 0L
        showAudioRetryState.value = false
        updateAudioStep(SessionStepStatus.IN_PROGRESS)
        wv.evaluateJavascript(BbbAutomationScripts.TRY_JOIN_LISTEN_ONLY_JS) { raw ->
            when (raw?.trim('"').orEmpty()) {
                "already_connected" -> {
                    updateAudioStep(SessionStepStatus.DONE)
                    if (isWakeTestSession()) {
                        wakeTestAudioDone = true
                        maybeRecordWakeTestSuccess()
                    }
                }
                "connecting" -> {
                    showAudioRetryState.value = false
                    updateAudioStep(SessionStepStatus.IN_PROGRESS)
                }
                "clicked_listen_only" -> logEvent(LogCategory.SESSION, "تلاش مجدد صوت: «تنها شنونده» زده شد.")
                "clicked_join_audio" -> logEvent(LogCategory.SESSION, "تلاش مجدد صوت: «پیوستن به صوت جلسه» زده شد.")
                else -> {
                    showAudioRetryState.value = true
                    updateAudioStep(SessionStepStatus.FAILED)
                }
            }
        }
    }

    /**
     * Clicks the exact ReactModal close button `button[aria-label="بستن جزئیات جلسه"]`,
     * waits for unmount, verifies closure via [BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS],
     * and retries once if the modal is still open. Runs on every monitor tick after entry + audio
     * so if the modal ever reappears, it is closed again automatically.
     */
    private fun dismissSessionDetailsAndVerify(wv: WebView) {
        if (sessionDetailsDismissInFlight) return
        sessionDetailsDismissInFlight = true
        lifecycleScope.launch {
            try {
                if (webViewRef !== wv) return@launch
                val firstClick = evalJsString(wv, BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS)
                if (firstClick != "clicked") {
                    if (isWakeTestSession()) {
                        wakeTestModalSawNone = true
                        maybeRecordWakeTestSuccess()
                    }
                    return@launch
                }

                delay(450L)
                if (webViewRef !== wv) return@launch
                val afterFirst = evalJsString(wv, BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS)
                if (afterFirst == "closed") {
                    logEvent(LogCategory.SESSION, "پنجره «جزئیات جلسه» بسته شد و بسته شدن آن تأیید شد.")
                    if (isWakeTestSession()) {
                        wakeTestModalClosed = true
                        maybeRecordWakeTestSuccess()
                    }
                    return@launch
                }

                // Still open after first click — retry once and re-verify
                evalJsString(wv, BbbAutomationScripts.DISMISS_SESSION_DETAILS_MODAL_JS)
                delay(450L)
                if (webViewRef !== wv) return@launch
                val afterSecond = evalJsString(wv, BbbAutomationScripts.IS_SESSION_DETAILS_MODAL_OPEN_JS)
                if (afterSecond == "closed") {
                    logEvent(LogCategory.SESSION, "پنجره «جزئیات جلسه» با تلاش دوم بسته شد و تأیید شد.")
                    if (isWakeTestSession()) {
                        wakeTestModalClosed = true
                        maybeRecordWakeTestSuccess()
                    }
                } else {
                    logEvent(LogCategory.SESSION, "پنجره «جزئیات جلسه» هنوز باز است؛ در بررسی بعدی دوباره تلاش می‌شود.")
                }
            } finally {
                sessionDetailsDismissInFlight = false
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
    }

    private suspend fun closeMobileChatPanelDetailed(wv: WebView): String {
        if (chatSendInFlight) return "send_in_flight"
        if (chatPanelOpeningInFlight) return "opening_in_flight"
        chatPanelOpeningInFlight = true
        try {
            var hidChatOnce = false
            repeat(2) {
                val result = evalJsString(wv, BbbAutomationScripts.CLOSE_CHAT_PANEL_JS)
                when (result) {
                    "", "null" -> return "js_empty_or_timeout"
                    "modal_blocking" -> return "modal_blocking"
                    "already_closed" -> {
                        chatPanelAutoOpenedOnce = true
                        return "closed"
                    }
                    "clicked_hide_chat" -> {
                        hidChatOnce = true
                        delay(300L)
                    }
                    "clicked_close_drawer" -> {
                        delay(300L)
                        chatPanelAutoOpenedOnce = true
                        return "closed"
                    }
                    "not_found" -> {
                        if (hidChatOnce) return@repeat
                        return "close_not_found"
                    }
                    else -> delay(250L)
                }
            }
            val ready = evalJsString(wv, BbbAutomationScripts.CHECK_CHAT_READY_JS)
            return if (ready != "ready" && ready != "input_disabled") {
                chatPanelAutoOpenedOnce = true
                "closed"
            } else {
                "close_not_found"
            }
        } finally {
            chatPanelOpeningInFlight = false
        }
    }

    private fun openBbbChatNow() {
        val wv = webViewRef ?: run {
            setQuickFeedback("صفحه آماده نیست", isError = true)
            return
        }
        if (!isLikelyBbbPage() && !detectedBbbDom) {
            setQuickFeedback("ابتدا وارد اتاق کلاس شوید", isError = true)
            return
        }
        lifecycleScope.launch {
            val ready = evalJsString(wv, BbbAutomationScripts.CHECK_CHAT_READY_JS)
            if (ready == "ready" || ready == "input_disabled") {
                when (val result = closeMobileChatPanelDetailed(wv)) {
                    "closed" -> {
                        isChatOpenState.value = false
                        setQuickFeedback("پنل گپ بسته شد", isError = false)
                    }
                    "send_in_flight" -> setQuickFeedback("در حال ارسال پیام؛ چند لحظه صبر کنید", isError = false)
                    "modal_blocking" -> setQuickFeedback("ابتدا پنجره باز روی صفحه را ببندید", isError = true)
                    "opening_in_flight" -> Unit
                    else -> {
                        setQuickFeedback("امکان تغییر وضعیت گپ فراهم نشد", isError = true)
                        logEvent(LogCategory.SESSION, "بستن دستی پنل گپ ناموفق بود: $result")
                    }
                }
            } else {
                when (val result = ensureMobileChatPanelOpenDetailed(wv, markAutoOpenedOnSuccess = true)) {
                    "ready" -> {
                        isChatOpenState.value = true
                        setQuickFeedback("پنل گپ باز شد", isError = false)
                    }
                    "modal_blocking" -> setQuickFeedback("ابتدا پنجره باز روی صفحه را ببندید", isError = true)
                    "opening_in_flight" -> Unit
                    else -> {
                        setQuickFeedback("امکان تغییر وضعیت گپ فراهم نشد", isError = true)
                        logEvent(LogCategory.SESSION, "باز کردن دستی پنل گپ ناموفق بود: $result")
                    }
                }
            }
        }
    }

    internal fun fitBbbSlideNow(
        wv: WebView? = webViewRef,
        delayMillis: Long = 0L,
        userTriggered: Boolean = false
    ) {
        val target = wv ?: return
        if (sessionClosedCleanly || webViewRef !== target) return
        if (!userTriggered && !isLikelyBbbPage() && !detectedBbbDom) return
        lifecycleScope.launch {
            if (delayMillis > 0L) delay(delayMillis)
            if (sessionClosedCleanly || webViewRef !== target) return@launch
            if (userTriggered) {
                repeat(3) {
                    runCatching { target.zoomOut() }
                }
            }
            var result = evalJsString(target, BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS)
            if (userTriggered && result == "not_found") {
                delay(300L)
                if (sessionClosedCleanly || webViewRef !== target) return@launch
                result = evalJsString(target, BbbAutomationScripts.FIT_SLIDE_TO_SCREEN_JS)
            }
            if (userTriggered) {
                val msg = when (result) {
                    "clicked_fit_to_width", "already_active" -> "اسلاید متناسب با صفحه تنظیم شد."
                    "chat_covering_slide" -> "برای تنظیم اسلاید ابتدا پنل گپ را ببندید."
                    else -> "نمایش صفحه بازتنظیم شد."
                }
                setQuickFeedback(msg, isError = result == "chat_covering_slide")
                logEvent(LogCategory.SESSION, "تنظیم دستی اسلاید روی صفحه ($result).")
            }
        }
    }

    private fun maybeRecordWakeTestSuccess() {
        if (!isWakeTestSession() || wakeTestOutcomeRecorded) return
        if (!wakeTestAudioDone || !wakeTestGreetingSent) return
        wakeTestOutcomeRecorded = true
        val modalNote = when {
            wakeTestModalClosed -> "پنجره جزئیات جلسه بسته شد"
            wakeTestModalSawNone -> "پنجره جزئیات جلسه نمایش داده نشد"
            else -> "بررسی پنجره جزئیات ادامه یافت"
        }
        val detail = "موفق: گوشی بیدار شد، وارد جلسه تست LMS شد، صوت تنها شنونده وصل شد، $modalNote و سلام ارسال شد."
        ClassScheduler.tryRecordWakeTestOutcome(
            context = this,
            runId = wakeTestRunId,
            status = WakeTestStatus.SUCCEEDED,
            detailFa = detail
        )
        logEvent(LogCategory.SESSION, "نتیجه تست بیدار شدن: $detail")
    }

    /**
     * Opens the mobile BBB Public Chat side panel step-by-step if collapsed
     * (toggle drawer -> public chat under پیام‌ها -> verify input visible),
     * guarded against re-entry via [chatPanelOpeningInFlight].
     * Sets [chatPanelAutoOpenedOnce] ONLY after verified success when [markAutoOpenedOnSuccess] is true.
     */
    private suspend fun ensureMobileChatPanelOpen(
        wv: WebView,
        markAutoOpenedOnSuccess: Boolean = false
    ): Boolean {
        if (chatPanelOpeningInFlight) return false
        return ensureMobileChatPanelOpenDetailed(
            wv = wv,
            markAutoOpenedOnSuccess = markAutoOpenedOnSuccess
        ) == "ready"
    }

    private suspend fun ensureMobileChatPanelOpenDetailed(
        wv: WebView,
        markAutoOpenedOnSuccess: Boolean = false,
        alreadyReserved: Boolean = false
    ): String {
        if (!alreadyReserved) {
            if (chatPanelOpeningInFlight) return "opening_in_flight"
            chatPanelOpeningInFlight = true
        }
        try {
            val app = application as LmsAssistantApp
            var lastFailure = "chat_waiting"
            repeat(5) {
                val res = evalJsString(wv, BbbAutomationScripts.OPEN_CHAT_PANEL_JS)
                if (res.isBlank() || res == "null") {
                    return "js_empty_or_timeout"
                }
                when (res) {
                    "already_open" -> {
                        if (markAutoOpenedOnSuccess) chatPanelAutoOpenedOnce = true
                        wv.evaluateJavascript(
                            BbbAutomationScripts.buildInstallChatObserverJs(resolveCurrentUserDisplayName(app)),
                            null
                        )
                        return "ready"
                    }
                    "modal_blocking" -> return "modal_blocking"
                    "chat_input_disabled" -> return "chat_input_disabled"
                    "not_found" -> return "chat_not_found"
                    "drawer_already_open" -> {
                        lastFailure = "drawer_already_open"
                        delay(350L)
                    }
                    "clicked_users_drawer" -> {
                        delay(550L)
                    }
                    "clicked_public_chat" -> {
                        delay(550L)
                        val readyRes = evalJsString(wv, BbbAutomationScripts.CHECK_CHAT_READY_JS)
                        when (readyRes) {
                            "ready" -> {
                                if (markAutoOpenedOnSuccess) chatPanelAutoOpenedOnce = true
                                wv.evaluateJavascript(
                                    BbbAutomationScripts.buildInstallChatObserverJs(resolveCurrentUserDisplayName(app)),
                                    null
                                )
                                return "ready"
                            }
                            "input_disabled" -> return "chat_input_disabled"
                            "", "null" -> return "js_empty_or_timeout"
                            else -> lastFailure = "chat_waiting"
                        }
                    }
                    else -> {
                        delay(350L)
                    }
                }
            }
            val finalReady = evalJsString(wv, BbbAutomationScripts.CHECK_CHAT_READY_JS)
            return when (finalReady) {
                "ready" -> {
                    if (markAutoOpenedOnSuccess) chatPanelAutoOpenedOnce = true
                    wv.evaluateJavascript(
                        BbbAutomationScripts.buildInstallChatObserverJs(resolveCurrentUserDisplayName(app)),
                        null
                    )
                    "ready"
                }
                "input_disabled" -> "chat_input_disabled"
                "", "null" -> "js_empty_or_timeout"
                else -> lastFailure
            }
        } finally {
            chatPanelOpeningInFlight = false
        }
    }

    /**
     * Sends a message (greeting / farewell / quick comment) after ensuring chat panel is open
     * (when [allowAutoOpenPanel] is true), and verifies delivery in the DOM.
     */
    private suspend fun sendMessageViaOpenChat(
        wv: WebView,
        text: String,
        allowAutoOpenPanel: Boolean = true
    ): String {
        val panelStatus = if (allowAutoOpenPanel) {
            ensureMobileChatPanelOpenDetailed(wv, markAutoOpenedOnSuccess = true)
        } else {
            when (val readyRes = evalJsString(wv, BbbAutomationScripts.CHECK_CHAT_READY_JS)) {
                "ready" -> "ready"
                "input_disabled" -> "input_disabled"
                "", "null" -> "js_empty_or_timeout"
                else -> "chat_waiting"
            }
        }
        if (panelStatus != "ready") return panelStatus

        val sendTime = monotonicNowMillis()
        lastSentMessageNorm = PersianTextUtils.normalizePersianForMatch(text)
        lastSentMessageAtMillis = sendTime

        val sendRes = evalJsString(wv, BbbAutomationScripts.buildSendChatMessageJs(text))
        if (sendRes != "clicked_send" && sendRes != "pressed_enter") {
            lastSentMessageNorm = ""
            lastSentMessageAtMillis = 0L
            return sendRes
        }
        delay(450L)
        val verified = evalJsString(wv, BbbAutomationScripts.buildVerifyChatMessageSentJs(text))
        if (verified == "verified_in_list" || verified == "verified_cleared") {
            lastSentMessageAtMillis = monotonicNowMillis()
        }
        return verified
    }

    private fun sendAutoMessageWithPanelOpen(
        kind: ActiveMessageKind,
        text: String,
        reason: String,
        allowAutoOpenPanel: Boolean
    ) {
        if (sessionClosedCleanly || classEndDetector.isConfirmed()) {
            return
        }
        val wv = webViewRef ?: run {
            if (kind == ActiveMessageKind.FAREWELL) {
                farewellSentFlag = false
                farewellCounter.rollbackUnsent()
            } else {
                greetingSentFlag = false
            }
            return
        }
        if (chatSendInFlight) {
            if (pendingAutoMessages.none { it.kind == kind }) {
                pendingAutoMessages.addLast(QueuedAutoMessage(kind, text, reason, allowAutoOpenPanel))
            }
            return
        }
        chatSendInFlight = true
        if (kind == ActiveMessageKind.GREETING) {
            updateGreetingStep(SessionStepStatus.IN_PROGRESS)
        }

        lifecycleScope.launch {
            try {
                if (sessionClosedCleanly || classEndDetector.isConfirmed()) return@launch
                val result = sendMessageViaOpenChat(wv, text, allowAutoOpenPanel = allowAutoOpenPanel)
                if (sessionClosedCleanly || classEndDetector.isConfirmed()) return@launch
                val verified = (result == "verified_in_list" || result == "verified_cleared")
                val app = application as LmsAssistantApp
                val verifiedAt = unifiedNowMillis()
                if (verified) {
                    when (kind) {
                        ActiveMessageKind.GREETING -> {
                            greetingSentFlag = true
                            chatConfirmController.markAlreadySent(ConfirmMessageKind.GREETING)
                            pendingChatConfirmState.value = chatConfirmController.pending
                            updateGreetingStep(SessionStepStatus.DONE)
                            if (!isAnyTestSession() && classId.isNotBlank()) {
                                app.container.repository.markGreetingSentDurable(
                                    buildSessionSnapshot(),
                                    nowMillis = verifiedAt
                                )
                            }
                            ClassAssistantService.updateStatus(
                                this@SessionActivity,
                                "وارد کلاس شدی • سلام ارسال شد",
                                greetingSent = true
                            )
                            if (isWakeTestSession()) {
                                wakeTestGreetingSent = true
                                maybeRecordWakeTestSuccess()
                            }
                        }
                        ActiveMessageKind.FAREWELL -> {
                            farewellSentFlag = true
                            farewellCounter.onConfirmationApproved()
                            chatConfirmController.markAlreadySent(ConfirmMessageKind.FAREWELL)
                            pendingChatConfirmState.value = chatConfirmController.pending
                            progressState.value = progressState.value.copy(
                                closingStatus = SessionStepStatus.DONE,
                                closingLabel = "خداحافظی ارسال شد"
                            )
                            if (!isAnyTestSession() && classId.isNotBlank()) {
                                // Sending farewell is a user chat flag ONLY; never marks class ended on server.
                                app.container.repository.markFarewellSentDurable(
                                    buildSessionSnapshot(),
                                    nowMillis = verifiedAt
                                )
                            }
                            ClassAssistantService.updateStatus(
                                this@SessionActivity,
                                "پیام «$text» ارسال شد",
                                closingSent = true
                            )
                        }
                    }
                    app.container.repository.log(
                        LogCategory.MESSAGE,
                        "ارسال تأییدشده پیام «$text» ($result) — $reason",
                        classTitle = classTitle
                    )
                } else if (kind == ActiveMessageKind.GREETING && SessionStage4Rules.isTransientChatFailure(result)) {
                    greetingSentFlag = false
                    greetingAttempts = (greetingAttempts - 1).coerceAtLeast(0)
                    updateGreetingStep(SessionStepStatus.PENDING)
                    logEvent(
                        LogCategory.SESSION,
                        "تلاش ارسال سلام موقتاً به تعویق افتاد (وضعیت: $result)؛ شمارنده تلاش مصرف نشد."
                    )
                } else {
                    when (kind) {
                        ActiveMessageKind.GREETING -> {
                            greetingSentFlag = false
                            updateGreetingStep(SessionStepStatus.FAILED)
                        }
                        ActiveMessageKind.FAREWELL -> {
                            farewellSentFlag = false
                            farewellCounter.rollbackUnsent()
                            progressState.value = progressState.value.copy(
                                closingStatus = SessionStepStatus.FAILED,
                                closingLabel = "خداحافظی ارسال نشد"
                            )
                        }
                    }
                    logEvent(LogCategory.ERROR, "ارسال پیام «$text» تأیید نشد (وضعیت: $result)؛ پرچم پایدار ثبت نشد.")
                }
            } finally {
                chatSendInFlight = false
                drainPendingAutoMessages()
            }
        }
    }

    private fun drainPendingAutoMessages() {
        if (sessionClosedCleanly || classEndDetector.isConfirmed()) {
            pendingAutoMessages.clear()
            return
        }
        if (chatSendInFlight || webViewRef == null) return
        val next = pendingAutoMessages.removeFirstOrNull() ?: return
        sendAutoMessageWithPanelOpen(next.kind, next.text, next.reason, next.allowAutoOpenPanel)
    }

    private fun stopWaitingGracefully(waitedMinutes: Int) {
        if (sessionClosedCleanly) return
        sessionClosedCleanly = true
        waitingSessionRenewJob?.cancel()
        waitingSessionRenewJob = null
        waitingSessionRenewInFlight = false
        val stopMessage = SessionStage4Rules.buildWaitingStoppedMessage(waitedMinutes)
        waitingRoomActive = false
        waitingSinceMillis = 0L
        lastWaitingReloadMillis = 0L
        lastWaitingSessionRenewMillis = 0L
        loadStartedMillis = 0L
        bbbTimerResetOnFirstUrl = false
        bbbEmptyReloadDone = false
        offlinePausedSinceMillis = 0L
        totalOfflinePausedMillis = 0L
        greetingAttempts = 0
        chatPanelOpeningInFlight = false
        isChatOpenState.value = false
        pendingAutoMessages.clear()
        quickCommentConfirmController.onSessionClosed()
        pendingQuickConfirmState.value = null
        chatConfirmController.onSessionClosed()
        pendingChatConfirmState.value = null
        errorState.value = null
        errorStepState.value = null
        showLoadingOverlayState.value = false
        showTopProgressState.value = false
        showAudioRetryState.value = false
        waitingStoppedState.value = true
        completedReasonState.value = stopMessage
        updateEntryStep(SessionStepStatus.DISABLED, stopMessage)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val staleWv = webViewRef
        webViewRef = null
        lastLoadedUrlInFactory = ""
        staleWv?.post { destroyWebViewSafely(staleWv) }

        logEvent(LogCategory.SESSION, stopMessage)
        ClassAssistantService.stop(this)
    }

    private fun retryWaitingSession(app: LmsAssistantApp) {
        waitingSessionRenewJob?.cancel()
        waitingSessionRenewJob = null
        waitingSessionRenewInFlight = false
        sessionClosedCleanly = false
        waitingStoppedState.value = false
        completedReasonState.value = null
        waitingRoomActive = false
        waitingSinceMillis = 0L
        lastWaitingReloadMillis = 0L
        lastWaitingSessionRenewMillis = 0L
        loadStartedMillis = 0L
        bbbTimerResetOnFirstUrl = false
        bbbEmptyReloadDone = false
        offlinePausedSinceMillis = 0L
        totalOfflinePausedMillis = 0L
        greetingAttempts = 0
        chatPanelOpeningInFlight = false
        isChatOpenState.value = false
        lastGreetingSkipLogKey = ""
        retryGenerationState.value += 1
        applyLockScreenWakeFlags()
        lifecycleScope.launch {
            prepareAndLoadSession(app)
        }
    }

    private fun completeSessionCleanly(reasonFa: String) {
        if (sessionClosedCleanly) return
        sessionClosedCleanly = true
        waitingSessionRenewJob?.cancel()
        waitingSessionRenewJob = null
        waitingSessionRenewInFlight = false
        waitingStoppedState.value = false
        greetingAttempts = 0
        chatPanelOpeningInFlight = false
        isChatOpenState.value = false
        pendingAutoMessages.clear()
        quickCommentConfirmController.onSessionClosed()
        pendingQuickConfirmState.value = null
        chatConfirmController.onSessionClosed()
        pendingChatConfirmState.value = null
        errorState.value = null
        errorStepState.value = null
        showLoadingOverlayState.value = false
        showTopProgressState.value = false
        showAudioRetryState.value = false
        completedReasonState.value = reasonFa
        updateEntryStep(SessionStepStatus.DONE, "کلاس به پایان رسید")

        val staleWv = webViewRef
        webViewRef = null
        staleWv?.post { destroyWebViewSafely(staleWv) }

        val app = application as LmsAssistantApp
        if (isWakeTestSession() && !wakeTestOutcomeRecorded) {
            if (wakeTestAudioDone && wakeTestGreetingSent) {
                maybeRecordWakeTestSuccess()
            } else {
                wakeTestOutcomeRecorded = true
                val detail = "اتاق تست پیش از تکمیل مراحل پایان یافت ($reasonFa | صوت: ${if (wakeTestAudioDone) "وصل" else "ناقص"} | سلام: ${if (wakeTestGreetingSent) "ارسال شد" else "ارسال نشد"})."
                ClassScheduler.tryRecordWakeTestOutcome(
                    context = this,
                    runId = wakeTestRunId,
                    status = WakeTestStatus.FAILED,
                    detailFa = detail
                )
            }
        }

        lifecycleScope.launch {
            if (!isWakeTestSession() && classId.isNotBlank()) {
                app.container.repository.markEndedByInstructor(classId)
            }
            app.container.repository.log(
                LogCategory.SESSION,
                "پایان کلاس تأیید شد ($reasonFa) — کلاس تمام‌شده ثبت شد و صفحه جلسه به‌صورت خودکار بسته شد.",
                classTitle = classTitle
            )
        }

        ClassAssistantService.stopCompleted(this, classId, classTitle)

        lifecycleScope.launch {
            delay(1_200L)
            if (!isFinishing && !isDestroyed) {
                finish()
            }
        }
    }

    private fun dispatchConfirmedChatMessage(action: ChatConfirmationAction.SendOnce) {
        if (sessionClosedCleanly || classEndDetector.isConfirmed()) return
        val monotonicNow = monotonicNowMillis()
        when (action.kind) {
            ConfirmMessageKind.GREETING -> {
                lastGreetingAttemptMillis = monotonicNow
                sendAutoMessageWithPanelOpen(
                    kind = ActiveMessageKind.GREETING,
                    text = action.text,
                    reason = "ارسال سلام پس از تأیید کاربر",
                    allowAutoOpenPanel = true
                )
            }
            ConfirmMessageKind.FAREWELL -> {
                farewellCounter.onConfirmationApproved()
                sendAutoMessageWithPanelOpen(
                    kind = ActiveMessageKind.FAREWELL,
                    text = action.text,
                    reason = "ارسال خداحافظی پس از تأیید کاربر",
                    allowAutoOpenPanel = true
                )
            }
        }
    }

    private fun sendQuickComment(chipIndex: Int, comment: String) {
        val clean = comment.trim()
        if (clean.isEmpty()) return
        val wv = webViewRef ?: run {
            setQuickFeedback("صفحه آماده نیست", isError = true)
            updateChipStatus(chipIndex, QuickChipStatus.FAILED)
            return
        }
        if (!isLikelyBbbPage()) {
            setQuickFeedback("ابتدا وارد اتاق کلاس شوید", isError = true)
            updateChipStatus(chipIndex, QuickChipStatus.FAILED)
            return
        }
        if (chatSendInFlight) {
            setQuickFeedback("در حال ارسال پیام قبلی...", isError = false)
            return
        }

        chatSendInFlight = true
        updateChipStatus(chipIndex, QuickChipStatus.SENDING)
        setQuickFeedback("در حال باز کردن چت و ارسال...", isError = false)

        lifecycleScope.launch {
            try {
                val result = sendMessageViaOpenChat(wv, clean, allowAutoOpenPanel = true)
                val verified = (result == "verified_in_list" || result == "verified_cleared")
                if (verified) {
                    updateChipStatus(chipIndex, QuickChipStatus.SENT)
                    setQuickFeedback("ارسال شد: «$clean»", isError = false)
                    val app = application as LmsAssistantApp
                    val verifiedAt = unifiedNowMillis()
                    val normalizedClean = PersianTextUtils.normalizePersianForMatch(clean)
                    val normalizedGreeting = PersianTextUtils.normalizePersianForMatch(greetingSettings.sanitizedMessageText)
                    if (normalizedClean.isNotEmpty() && normalizedClean == normalizedGreeting) {
                        greetingSentFlag = true
                        chatConfirmController.markAlreadySent(ConfirmMessageKind.GREETING)
                        pendingChatConfirmState.value = chatConfirmController.pending
                        updateGreetingStep(SessionStepStatus.DONE)
                        if (!isAnyTestSession() && classId.isNotBlank()) {
                            app.container.repository.markGreetingSentDurable(
                                buildSessionSnapshot(),
                                nowMillis = verifiedAt
                            )
                        }
                    } else if (farewellCounter.onUserSentMessage(clean, farewellSettings)) {
                        farewellSentFlag = true
                        chatConfirmController.markAlreadySent(ConfirmMessageKind.FAREWELL)
                        pendingChatConfirmState.value = chatConfirmController.pending
                        progressState.value = progressState.value.copy(
                            closingStatus = SessionStepStatus.DONE,
                            closingLabel = "خداحافظی ارسال شد (دستی)"
                        )
                        if (!isAnyTestSession() && classId.isNotBlank()) {
                            app.container.repository.markFarewellSentDurable(
                                buildSessionSnapshot(),
                                nowMillis = verifiedAt
                            )
                        }
                    }
                    app.container.repository.log(
                        LogCategory.MESSAGE,
                        "ارسال سریع تأییدشده: «$clean» ($result)",
                        classTitle = classTitle
                    )
                } else {
                    updateChipStatus(chipIndex, QuickChipStatus.FAILED)
                    val reason = when (result) {
                        "modal_blocking" -> "ابتدا پنجره باز روی صفحه را ببندید"
                        "chat_input_disabled", "input_disabled" -> "ورودی گپ هنوز فعال نیست"
                        "chat_not_found", "chat_waiting", "drawer_already_open",
                        "chat_input_hidden", "opening_in_flight", "js_empty_or_timeout" -> "پنل گپ باز نشد"
                        else -> "ارسال نشد"
                    }
                    setQuickFeedback(reason, isError = true)
                    logEvent(LogCategory.ERROR, "ارسال سریع «$clean» ناموفق ($result).")
                }
            } finally {
                chatSendInFlight = false
                drainPendingAutoMessages()
            }
        }
    }

    private fun updateChipStatus(index: Int, status: QuickChipStatus) {
        quickChipStatusesState.value = quickChipStatusesState.value.toMutableMap().apply {
            put(index, status)
        }
    }

    private fun setQuickFeedback(message: String, isError: Boolean) {
        quickFeedbackIsErrorState.value = isError
        quickFeedbackState.value = message
    }

    private fun failSession(step: String, message: String, url: String = "") {
        if (sessionClosedCleanly || classEndDetector.isConfirmed()) return
        waitingSessionRenewJob?.cancel()
        waitingSessionRenewJob = null
        waitingSessionRenewInFlight = false
        waitingStoppedState.value = false
        greetingAttempts = 0
        chatPanelOpeningInFlight = false
        isChatOpenState.value = false
        pendingAutoMessages.clear()
        quickCommentConfirmController.onSessionClosed()
        pendingQuickConfirmState.value = null
        chatConfirmController.onSessionClosed()
        pendingChatConfirmState.value = null
        val staleWv = webViewRef
        webViewRef = null
        lastLoadedUrlInFactory = ""
        staleWv?.post { destroyWebViewSafely(staleWv) }
        showLoadingOverlayState.value = false
        showTopProgressState.value = false
        errorStepState.value = step
        errorState.value = message
        updateEntryStep(SessionStepStatus.FAILED)
        val app = application as LmsAssistantApp
        if (!isWakeTestSession() && classId.isNotBlank()) {
            lifecycleScope.launch {
                app.container.repository.updateUserAttendance(
                    classId,
                    UserAttendanceStatus.ERROR,
                    SessionStatus.ERROR
                )
            }
        }
        val safeUrl = BbbWebViewConfig.redactSensitiveUrl(url)
        if (isWakeTestSession() && !wakeTestOutcomeRecorded) {
            wakeTestOutcomeRecorded = true
            ClassScheduler.tryRecordWakeTestOutcome(
                context = this,
                runId = wakeTestRunId,
                status = WakeTestStatus.FAILED,
                detailFa = "ناموفق در مرحله «$step»: $message"
            )
        }
        logEvent(LogCategory.ERROR, "مرحله «$step»: $message" + if (safeUrl.isNotBlank()) " | $safeUrl" else "")
        app.container.recordDiagnostic(
            DiagnosticSnapshot(
                timestampMillis = unifiedNowMillis(),
                stageFa = step,
                loginResultFa = "انجام شد",
                entryUrls = if (safeUrl.isNotBlank()) listOf(safeUrl) else emptyList(),
                errorDetail = message
            )
        )
    }

    private fun unifiedNowMillis(): Long =
        (application as LmsAssistantApp).container.lmsClient.serverClock.adjustedNowMillis()

    private fun monotonicNowMillis(): Long = SystemClock.elapsedRealtime()

    private fun resolveCurrentUserDisplayName(app: LmsAssistantApp): String =
        userDisplayName.ifBlank { app.container.userDisplayName.value.orEmpty() }

    private fun buildSessionSnapshot(): ClassSession = ClassSession(
        id = classId,
        title = classTitle,
        startTimeMillis = startTimeMillis,
        endTimeMillis = endTimeMillis,
        joinUrl = joinUrl,
        sourceDateLabel = sourceDateLabel,
        greetingSent = greetingSentFlag,
        closingSent = farewellSentFlag
    )

    private fun handleIncomingChatMessage(
        messageId: String?,
        senderId: String?,
        senderName: String,
        text: String,
        isSelf: Boolean,
        isInstructor: Boolean,
        isPreJoin: Boolean
    ) {
        if (sessionClosedCleanly || classEndDetector.isConfirmed() || isWakeTestSession()) return
        val app = application as LmsAssistantApp
        val serverClock = app.container.lmsClient.serverClock
        val serverNow = serverClock.adjustedNowMillis()
        val monotonicNow = monotonicNowMillis()

        // 8-second echo guard: ignore our own recently dispatched message if DOM echoes it
        if (SessionStage4Rules.isEchoMessage(
                incomingText = text,
                lastSentTextNorm = lastSentMessageNorm,
                lastSentAtMillis = lastSentMessageAtMillis,
                nowMillis = monotonicNow
            )
        ) {
            return
        }

        // Manual farewell detection from user's own chat messages
        if (isSelf && farewellCounter.onUserSentMessage(text, farewellSettings)) {
            farewellSentFlag = true
            chatConfirmController.markAlreadySent(ConfirmMessageKind.FAREWELL)
            pendingChatConfirmState.value = chatConfirmController.pending
            progressState.value = progressState.value.copy(
                closingStatus = SessionStepStatus.DONE,
                closingLabel = "خداحافظی ارسال شد (دستی)"
            )
            if (!isAnyTestSession() && classId.isNotBlank()) {
                lifecycleScope.launch {
                    app.container.repository.markFarewellSentDurable(
                        buildSessionSnapshot(),
                        nowMillis = serverNow
                    )
                }
            }
            logEvent(LogCategory.MESSAGE, "خداحافظی دستی کاربر در چت تشخیص داده شد؛ ارسال خودکار متوقف شد.")
            return
        }

        val counterDecision = farewellCounter.onChatMessageReceived(
            messageId = messageId,
            senderId = senderId,
            senderName = senderName,
            text = text,
            receivedAtMillis = serverNow,
            isSelf = isSelf,
            isInstructor = isInstructor,
            isPreJoin = isPreJoin,
            settings = farewellSettings
        )

        val policyAction = ChatTimePolicy.evaluateFarewell(
            session = buildSessionSnapshot(),
            settings = farewellSettings,
            serverClock = serverClock,
            counterDecision = counterDecision,
            alreadySent = farewellSentFlag,
            joinedAtMillis = joinedSessionAtMillis
        )

        when (policyAction) {
            is TimeAwareChatAction.AutoSend -> {
                sendAutoMessageWithPanelOpen(
                    kind = ActiveMessageKind.FAREWELL,
                    text = policyAction.text,
                    reason = policyAction.reason,
                    allowAutoOpenPanel = !chatPanelAutoOpenedOnce
                )
            }
            is TimeAwareChatAction.RequestConfirmation -> {
                val req = chatConfirmController.request(
                    kind = ConfirmMessageKind.FAREWELL,
                    eventKey = "farewell|$classId",
                    rawText = policyAction.text,
                    reason = policyAction.reason,
                    alreadySent = farewellSentFlag,
                    sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                )
                pendingChatConfirmState.value = chatConfirmController.pending
                if (req is ChatConfirmationAction.Ignore) {
                    farewellCounter.onConfirmationDeferred()
                }
            }
            is TimeAwareChatAction.Suppressed,
            is TimeAwareChatAction.DuplicateBlocked -> Unit
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configureSecureWebView(webView: WebView) {
        // Keep WebView natively focusable and clickable with ZERO touch listeners intercepting input
        webView.isFocusable = true
        webView.isFocusableInTouchMode = true
        webView.isClickable = true
        // Ask Android not to kill the active classroom renderer prematurely under memory pressure
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            webView.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
        }

        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(webView, true)

        with(webView.settings) {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = BbbWebViewConfig.USE_WIDE_VIEWPORT
            loadWithOverviewMode = BbbWebViewConfig.LOAD_WITH_OVERVIEW_MODE
            setSupportZoom(true)
            builtInZoomControls = true
            displayZoomControls = false
            cacheMode = WebSettings.LOAD_DEFAULT
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            mediaPlaybackRequiresUserGesture = false
            setSupportMultipleWindows(true)
            javaScriptCanOpenWindowsAutomatically = true
            // Use modern mobile Chrome UA (minimum Chrome 134) with standard viewport so BBB
            // accepts the browser and renders its responsive mobile layout without slide overflow
            val resolvedUa = BbbWebViewConfig.buildModernMobileChromeUserAgent(userAgentString)
            userAgentString = resolvedUa
            appliedUserAgent = userAgentString
        }

        webView.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun onChatMessageV2(payloadJson: String?) {
                    val raw = payloadJson.orEmpty()
                    if (raw.isBlank()) return
                    val parsed = runCatching { JSONObject(raw) }.getOrNull() ?: return
                    val messageId = parsed.optString("id").takeIf { it.isNotBlank() }
                    val senderId = if (parsed.isNull("senderId")) null else parsed.optString("senderId").takeIf { it.isNotBlank() }
                    val sender = parsed.optString("sender").orEmpty()
                    val text = parsed.optString("text").orEmpty()
                    val isSelf = parsed.optBoolean("isSelf", false)
                    val isInstructor = parsed.optBoolean("isInstructor", false)
                    val isPreJoin = parsed.optBoolean("isPreJoin", false)
                    runOnUiThread {
                        handleIncomingChatMessage(
                            messageId = messageId,
                            senderId = senderId,
                            senderName = sender,
                            text = text,
                            isSelf = isSelf,
                            isInstructor = isInstructor,
                            isPreJoin = isPreJoin
                        )
                    }
                }

                @JavascriptInterface
                fun onChatMessage(messageId: String?, senderName: String?, text: String?) {
                    val safeText = text.orEmpty()
                    val safeSender = senderName.orEmpty()
                    runOnUiThread {
                        handleIncomingChatMessage(
                            messageId = messageId,
                            senderId = null,
                            senderName = safeSender,
                            text = safeText,
                            isSelf = false,
                            isInstructor = false,
                            isPreJoin = false
                        )
                    }
                }
            },
            "AndroidBbbBridge"
        )

        webView.webChromeClient = object : WebChromeClient() {
            override fun onPermissionRequest(request: PermissionRequest?) {
                if (request == null) return
                // Allow only safe non-capture media playback permissions (never microphone, webcam, or screen capture)
                val safeResources = BbbWebViewConfig.filterListenOnlySafeResources(request.resources)
                if (safeResources.isNotEmpty()) {
                    request.grant(safeResources)
                } else {
                    request.deny()
                }
            }

            override fun onConsoleMessage(consoleMessage: ConsoleMessage?): Boolean {
                if (consoleMessage != null && consoleMessage.messageLevel() == ConsoleMessage.MessageLevel.ERROR) {
                    val cleanMsg = BbbWebViewConfig.redactSensitiveUrl(consoleMessage.message().orEmpty()).take(120)
                    val lower = cleanMsg.lowercase()
                    val isWaitingBootstrapNoise = (waitingRoomActive || !isLikelyBbbPage()) &&
                        (lower.contains("jquery") || lower.contains("bootstrap"))
                    if (cleanMsg.isNotBlank() && !isWaitingBootstrapNoise) {
                        lastConsoleError = cleanMsg
                    }
                }
                return super.onConsoleMessage(consoleMessage)
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                super.onProgressChanged(view, newProgress)
                if ((showLoadingOverlayState.value || showTopProgressState.value) && newProgress in 1..99) {
                    loadingDetailState.value = "بارگذاری صفحه ($newProgress٪)"
                }
                val current = currentUrlState.value
                if (newProgress >= 45 && isBigBlueButtonUrl(current) && showLoadingOverlayState.value) {
                    showLoadingOverlayState.value = false
                    showTopProgressState.value = true
                }
            }

            override fun onCreateWindow(
                view: WebView?,
                isDialog: Boolean,
                isUserGesture: Boolean,
                resultMsg: android.os.Message?
            ): Boolean {
                val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                var cleanedUp = false
                val tempWebView = WebView(this@SessionActivity).apply {
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                            val targetUrl = req?.url?.toString().orEmpty()
                            if (LmsUrlPolicy.isAllowedSessionUrl(targetUrl, extraAllowedHost)) {
                                view?.loadUrl(targetUrl)
                            }
                            if (!cleanedUp) {
                                cleanedUp = true
                                // Never destroy a WebView synchronously inside its own navigation callback
                                v?.post { destroyWebViewSafely(v) }
                            }
                            return true
                        }

                        override fun onRenderProcessGone(v: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                            if (!cleanedUp) {
                                cleanedUp = true
                                v?.post { destroyWebViewSafely(v) }
                            }
                            return true
                        }
                    }
                }
                tempWebView.postDelayed({
                    if (!cleanedUp) {
                        cleanedUp = true
                        destroyWebViewSafely(tempWebView)
                    }
                }, 5_000L)
                transport.webView = tempWebView
                resultMsg.sendToTarget()
                return true
            }
        }

        webView.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(
                view: WebView?,
                request: WebResourceRequest?
            ): Boolean {
                val url = request?.url?.toString().orEmpty()
                return if (LmsUrlPolicy.isAllowedSessionUrl(url, extraAllowedHost)) {
                    false
                } else {
                    val hostHint = runCatching { url.toUri().host }.getOrNull().orEmpty()
                    val msg = "هدایت به دامنه خارج از لیست مجاز مسدود شد ($hostHint)."
                    logEvent(LogCategory.ERROR, msg)
                    true
                }
            }

            override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                super.onPageStarted(view, url, favicon)
                pageFinishedOnce = false
                if (!url.isNullOrBlank()) {
                    currentUrlState.value = url
                    if (isBigBlueButtonUrl(url)) {
                        if (!bbbTimerResetOnFirstUrl) {
                            val now = monotonicNowMillis()
                            bbbTimerResetOnFirstUrl = true
                            bbbEmptyReloadDone = false
                            loadStartedMillis = now
                            totalOfflinePausedMillis = 0L
                            offlinePausedSinceMillis = if (isNetworkOfflineState.value) now else 0L
                        }
                        loadingTitleState.value = "در حال بارگذاری بیگ‌بلوباتن..."
                        loadingDetailState.value = "اتصال به اسلاید، کاربران و چت"
                    } else {
                        loadingTitleState.value = "در حال ورود به صفحه جلسه..."
                        loadingDetailState.value = BbbWebViewConfig.redactSensitiveUrl(url)
                    }
                }
            }

            override fun onPageFinished(view: WebView?, url: String?) {
                super.onPageFinished(view, url)
                pageFinishedOnce = true
                val finalUrl = url.orEmpty()
                if (finalUrl.isNotBlank()) currentUrlState.value = finalUrl
                if (isBigBlueButtonUrl(finalUrl)) {
                    // Reveal live BigBlueButton WebView immediately behind a slim non-blocking progress bar
                    showLoadingOverlayState.value = false
                    showTopProgressState.value = !detectedBbbDom
                    loadingTitleState.value = "آماده‌سازی اتاق بیگ‌بلوباتن..."
                    loadingDetailState.value = "در حال شناسایی اسلاید و پنل چت"
                } else {
                    if (sessionClosedCleanly) return
                    view?.evaluateJavascript(BbbAutomationScripts.READ_PAGE_TEXT_JS) { raw ->
                        if (sessionClosedCleanly) return@evaluateJavascript
                        val text = runCatching {
                            JSONTokener(raw ?: "\"\"").nextValue() as? String
                        }.getOrNull().orEmpty()
                        if (LmsUrlPolicy.looksLikeNotFoundText(text) &&
                            !(classEndDetector.hasEntered() && ClassEndDetector.isReturnedToLmsUrl(finalUrl))
                        ) {
                            failSession(
                                step = "ورود به جلسه (۴۰۴)",
                                message = "صفحه جلسه یافت نشد.",
                                url = finalUrl
                            )
                        } else if (text.isNotBlank()) {
                            showLoadingOverlayState.value = false
                            showTopProgressState.value = false
                        }
                    }
                }
            }

            override fun onReceivedError(
                view: WebView?,
                request: WebResourceRequest?,
                error: WebResourceError?
            ) {
                if (sessionClosedCleanly) return
                val safeUrl = BbbWebViewConfig.redactSensitiveUrl(request?.url?.toString().orEmpty())
                val code = error?.errorCode ?: 0
                val desc = error?.description?.toString().orEmpty().ifBlank { "خطای بارگذاری شبکه" }
                val hostHint = runCatching { safeUrl.toUri().host }.getOrNull().orEmpty()
                if (request?.isForMainFrame == true) {
                    failedDueToNetwork = true
                    val message = if (code == ERROR_HOST_LOOKUP) {
                        "نام سرور جلسه${if (hostHint.isNotBlank()) " ($hostHint)" else ""} در DNS پیدا نشد (خطای $code). اینترنت یا VPN را بررسی کنید و دوباره تلاش کنید."
                    } else {
                        "صفحه باز نشد: $desc"
                    }
                    failSession(
                        step = "اتصال به صفحه جلسه",
                        message = message,
                        url = safeUrl
                    )
                } else {
                    subresourceErrorCount++
                    val hostPath = safeUrl.substringBefore('?').take(60)
                    lastSubresourceError = if (code == ERROR_HOST_LOOKUP) {
                        "DNS ($hostHint)"
                    } else {
                        "$desc @ $hostPath"
                    }
                }
            }

            override fun onReceivedHttpError(
                view: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (sessionClosedCleanly) return
                if (errorResponse == null || errorResponse.statusCode < 400) return
                val safeUrl = BbbWebViewConfig.redactSensitiveUrl(request?.url?.toString().orEmpty())
                if (request?.isForMainFrame == true) {
                    failSession(
                        step = "پاسخ سرور جلسه (HTTP ${errorResponse.statusCode})",
                        message = "سرور جلسه خطای ${errorResponse.statusCode} برگرداند.",
                        url = safeUrl
                    )
                } else {
                    subresourceErrorCount++
                    val hostPath = safeUrl.substringBefore('?').take(60)
                    lastSubresourceError = "HTTP ${errorResponse.statusCode} @ $hostPath"
                }
            }

            override fun onReceivedSslError(
                view: WebView?,
                handler: SslErrorHandler?,
                error: SslError?
            ) {
                handler?.cancel()
                val rawErr = error?.url.orEmpty()
                val badUrl = BbbWebViewConfig.redactSensitiveUrl(rawErr.ifBlank { currentUrlState.value })
                if (SessionStage4Rules.shouldFailOnSslError(rawErr, currentUrlState.value.ifBlank { joinUrl })) {
                    failSession("گواهی امنیتی سرور جلسه (SSL)", com.example.network.LmsSessionClient.SSL_ERROR_MESSAGE_FA, badUrl)
                } else {
                    logEvent(LogCategory.ERROR, "خطای گواهی امنیتی منبع جانبی مسدود شد: $badUrl")
                }
            }

            override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                val isActiveView = (view === webViewRef)
                if (isActiveView) {
                    webViewRef = null
                    lastLoadedUrlInFactory = ""
                }
                view?.post { destroyWebViewSafely(view) }
                if (sessionClosedCleanly) return true
                val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    detail?.didCrash() == true
                } else {
                    true
                }
                val lastUrl = currentUrlState.value
                if (isActiveView) {
                    val reason = if (crashed) {
                        "موتور نمایش صفحه جلسه متوقف شد. برای شروع با WebView تازه روی «تلاش مجدد» بزنید."
                    } else {
                        "سیستم به دلیل کمبود حافظه موتور نمایش صفحه را بست. برای باز کردن دوباره روی «تلاش مجدد» بزنید."
                    }
                    failSession(
                        step = "رندر صفحه جلسه",
                        message = reason,
                        url = lastUrl
                    )
                }
                return true
            }
        }
    }

    private suspend fun prepareAndLoadSession(app: LmsAssistantApp) {
        errorState.value = null
        errorStepState.value = null
        failedDueToNetwork = false
        lastConsoleError = ""
        subresourceErrorCount = 0
        lastSubresourceError = ""
        readyToLoadState.value = false
        showLoadingOverlayState.value = true
        showTopProgressState.value = false
        showAudioRetryState.value = false
        detectedBbbDom = false
        isChatOpenState.value = false
        lastGreetingSkipLogKey = ""
        waitingRoomActive = false
        waitingSinceMillis = 0L
        lastWaitingReloadMillis = 0L
        lastWaitingSessionRenewMillis = 0L
        waitingSessionRenewJob?.cancel()
        waitingSessionRenewJob = null
        waitingSessionRenewInFlight = false
        pageFinishedOnce = false
        lastLoadedUrlInFactory = ""
        bbbTimerResetOnFirstUrl = false
        bbbEmptyReloadDone = false
        totalOfflinePausedMillis = 0L
        offlinePausedSinceMillis = if (isNetworkOfflineState.value) monotonicNowMillis() else 0L
        audioAttempts = 0
        lastAudioTapMillis = 0L
        lastGreetingAttemptMillis = 0L
        greetingAttempts = 0
        lastSentMessageNorm = ""
        lastSentMessageAtMillis = 0L
        joinedSessionAtMillis = null
        chatSendInFlight = false
        chatPanelOpeningInFlight = false
        chatPanelAutoOpenedOnce = false
        pendingAutoMessages.clear()
        quickCommentConfirmController.onSessionClosed()
        pendingQuickConfirmState.value = null
        chatConfirmController.reset()
        pendingChatConfirmState.value = null
        classEndDetector.reset()
        sessionClosedCleanly = false
        waitingStoppedState.value = false
        completedReasonState.value = null
        sessionDetailsDismissInFlight = false
        wakeTestStartedAtMillis = 0L
        wakeTestAudioDone = false
        wakeTestModalClosed = false
        wakeTestModalSawNone = false
        wakeTestGreetingSent = false
        wakeTestOutcomeRecorded = false
        quickChipStatusesState.value = emptyMap()

        val settings = app.container.settingsStore.getCurrent()
        // Explicit wake-up test always verifies full pipeline (listen-only audio + modal close + greeting)
        greetingSettings = if (isWakeTestSession()) {
            settings.greetingSettings.copy(mode = ChatMessageMode.AUTO)
        } else {
            settings.greetingSettings
        }
        farewellSettings = settings.farewellSettings
        greetingEnabled = if (isWakeTestSession()) true else settings.greetingEnabled
        joinAudioEnabled = if (isWakeTestSession()) true else settings.joinAudioEnabled
        confirmBeforeQuickComment = settings.confirmBeforeQuickComment
        extraAllowedHost = settings.extraBbbHost
        quickCommentsState.value = settings.quickComments

        val persisted = if (isAnyTestSession()) null else app.container.repository.getSessionById(classId)
        if (sourceDateLabel.isBlank() && persisted?.sourceDateLabel?.isNotBlank() == true) {
            sourceDateLabel = persisted.sourceDateLabel
        }
        if (userDisplayName.isBlank()) {
            userDisplayName = app.container.userDisplayName.value.orEmpty()
        }
        val durableFlags = if (isAnyTestSession()) {
            null
        } else {
            app.container.repository.getSessionMessageFlags(buildSessionSnapshot())
        }
        val greetDone = persisted?.greetingSent == true || durableFlags?.greetingSent == true
        val closeDone = persisted?.closingSent == true || durableFlags?.farewellSent == true
        greetingSentFlag = greetDone
        farewellSentFlag = closeDone
        farewellCounter = FarewellChatCounter(initialFarewellSent = closeDone)
        chatConfirmController.reset(greetingAlreadySent = greetDone, farewellAlreadySent = closeDone)
        if (isWakeTestSession()) {
            wakeTestStartedAtMillis = monotonicNowMillis()
            ClassScheduler.tryRecordWakeTestOutcome(
                context = this,
                runId = wakeTestRunId,
                status = WakeTestStatus.FIRED,
                detailFa = "صفحه جلسه تست باز شد؛ در حال ورود، اتصال صوت تنها شنونده، بستن جزئیات جلسه و ارسال سلام..."
            )
        }

        progressState.value = SessionUiProgress(
            entryStatus = SessionStepStatus.IN_PROGRESS,
            entryLabel = SessionUiProgress.buildEntryLabel(SessionStepStatus.IN_PROGRESS),
            audioStatus = if (joinAudioEnabled) SessionStepStatus.PENDING else SessionStepStatus.DISABLED,
            audioLabel = SessionUiProgress.buildAudioLabel(
                if (joinAudioEnabled) SessionStepStatus.PENDING else SessionStepStatus.DISABLED,
                joinAudioEnabled
            ),
            greetingStatus = when {
                !greetingEnabled -> SessionStepStatus.DISABLED
                greetDone -> SessionStepStatus.DONE
                else -> SessionStepStatus.PENDING
            },
            greetingLabel = SessionUiProgress.buildGreetingLabel(
                when {
                    !greetingEnabled -> SessionStepStatus.DISABLED
                    greetDone -> SessionStepStatus.DONE
                    else -> SessionStepStatus.PENDING
                },
                greetingEnabled
            ),
            closingStatus = if (closeDone) SessionStepStatus.DONE else SessionStepStatus.PENDING,
            closingLabel = if (closeDone) "خسته نباشید ارسال شد" else ""
        )

        if (!LmsUrlPolicy.isAllowedSessionUrl(joinUrl, extraAllowedHost)) {
            failSession(
                step = "اعتبارسنجی لینک جلسه",
                message = "لینک جلسه نامعتبر یا خارج از دامنه مجاز دانشگاه اصفهان است.",
                url = joinUrl
            )
            return
        }

        if (joinUrl.contains("/jaam/", ignoreCase = true)) {
            loadingTitleState.value = "در حال ورود به حساب LMS..."
            loadingDetailState.value = "آماده‌سازی نشست برای ورود به کلاس"
            val creds = app.container.credentialVault.load()
            when (val prep = app.container.lmsClient.ensureSessionForWebView(creds?.username, creds?.password)) {
                is WebViewSessionPrepResult.Ready -> {
                    app.container.repository.log(
                        LogCategory.SESSION,
                        "نشست LMS آماده شد | آدرس: ${BbbWebViewConfig.redactSensitiveUrl(joinUrl)}",
                        classTitle = classTitle
                    )
                }
                is WebViewSessionPrepResult.Failed -> {
                    failSession(
                        step = "احراز هویت در داشبورد LMS",
                        message = prep.reasonFa,
                        url = joinUrl
                    )
                    return
                }
            }
        }

        if (classId == "ui_lms_testroom") {
            startTimeMillis = unifiedNowMillis()
        }

        loadingTitleState.value = "در حال باز کردن صفحه جلسه..."
        loadingDetailState.value = BbbWebViewConfig.redactSensitiveUrl(joinUrl)
        app.container.repository.updateUserAttendance(
            classId,
            UserAttendanceStatus.ACTIVE_LISTENING,
            SessionStatus.ACTIVE_LISTENING
        )
        loadStartedMillis = monotonicNowMillis()
        totalOfflinePausedMillis = 0L
        offlinePausedSinceMillis = if (isNetworkOfflineState.value) loadStartedMillis else 0L
        val existingWv = webViewRef
        readyToLoadState.value = true
        if (existingWv != null && existingWv.isAttachedToWindow) {
            lastLoadedUrlInFactory = joinUrl
            existingWv.loadUrl(joinUrl)
        } else {
            // Let freshly created AndroidView factory/update trigger loadUrl cleanly
            lastLoadedUrlInFactory = ""
        }
    }

    private fun logEvent(category: LogCategory, message: String) {
        lifecycleScope.launch {
            val app = application as LmsAssistantApp
            app.container.repository.log(category, message, classTitle = classTitle)
        }
    }
}

/**
 * Pure Stage 4 rules extracted for deterministic JVM/Robolectric unit testing.
 */
internal object SessionStage4Rules {
    const val WAITING_RELOAD_LMS_MILLIS = 55_000L
    const val WAITING_RELOAD_BBB_LOBBY_MILLIS = 90_000L
    const val WAITING_SESSION_RENEW_MILLIS = 12 * 60_000L
    const val MAX_WAITING_WITH_END_MILLIS = 90 * 60_000L
    const val MAX_WAITING_NO_END_MILLIS = 60 * 60_000L
    const val ECHO_GUARD_MILLIS = 8_000L
    const val MAX_GREETING_ATTEMPTS = 4
    const val GREETING_MIN_INTERVAL_MILLIS = 8_000L
    const val AUDIO_CLICK_MIN_INTERVAL_MILLIS = 8_000L
    const val MAX_AUDIO_CLICK_ATTEMPTS = 6
    const val BBB_EMPTY_RELOAD_MILLIS = 30_000L
    const val BBB_LOADING_TIMEOUT_MILLIS = 80_000L
    const val WAKE_TEST_TIMEOUT_MILLIS = 65_000L

    fun buildWaitingStatusLabel(waitedMinutes: Int): String =
        "منتظر فعال شدن کلاس توسط استاد... (${waitedMinutes.coerceAtLeast(0)} دقیقه)"

    fun buildWaitingStoppedMessage(waitedMinutes: Int): String =
        "استاد پس از ${waitedMinutes.coerceAtLeast(0)} دقیقه وارد جلسه نشد؛ انتظار متوقف شد."

    fun shouldStopWaiting(
        waitingSinceMillis: Long,
        nowMillis: Long,
        endTimeMillis: Long,
        serverNowMillis: Long
    ): Boolean {
        if (waitingSinceMillis <= 0L) return false
        val waitedMillis = (nowMillis - waitingSinceMillis).coerceAtLeast(0L)
        return if (endTimeMillis > 0L) {
            waitedMillis >= MAX_WAITING_WITH_END_MILLIS || serverNowMillis >= endTimeMillis
        } else {
            waitedMillis >= MAX_WAITING_NO_END_MILLIS
        }
    }

    fun waitingReloadIntervalMillis(isOnBbbUrl: Boolean): Long =
        if (isOnBbbUrl) WAITING_RELOAD_BBB_LOBBY_MILLIS else WAITING_RELOAD_LMS_MILLIS

    fun shouldReloadOnNewIntent(
        currentClassId: String,
        currentJoinUrl: String,
        newClassId: String,
        newJoinUrl: String,
        isCurrentlyInsideBbb: Boolean
    ): Boolean {
        if (newJoinUrl.isBlank()) return false
        if (newClassId == currentClassId) {
            if (newJoinUrl == currentJoinUrl) return false
            if (isCurrentlyInsideBbb) return false
        }
        return true
    }

    fun shouldAutoOpenChatPanel(
        alreadyAutoOpenedOnce: Boolean,
        chatInputVisible: Boolean,
        chatSendInFlight: Boolean,
        audioReadyForModalDismiss: Boolean,
        needPanelForGreetingOrFarewell: Boolean,
        modalBlocking: Boolean = false,
        chatPanelOpeningInFlight: Boolean = false,
        sessionDetailsDismissInFlight: Boolean = false
    ): Boolean {
        if (alreadyAutoOpenedOnce) return false
        if (modalBlocking || chatPanelOpeningInFlight || sessionDetailsDismissInFlight) return false
        if (chatInputVisible || chatSendInFlight || !audioReadyForModalDismiss) return false
        return needPanelForGreetingOrFarewell
    }

    fun willAutoSendGreeting(
        canSendGreetingNow: Boolean,
        isWakeTest: Boolean,
        greetingAction: TimeAwareChatAction?
    ): Boolean = canSendGreetingNow && (isWakeTest || greetingAction is TimeAwareChatAction.AutoSend)

    fun shouldAutoOpenChatPanel(
        alreadyAutoOpenedOnce: Boolean,
        chatInputVisible: Boolean,
        chatSendInFlight: Boolean,
        chatPanelOpeningInFlight: Boolean,
        modalBlocking: Boolean,
        audioReady: Boolean,
        farewellMode: ChatMessageMode,
        isWakeTestSession: Boolean,
        sessionDetailsDismissInFlight: Boolean = false
    ): Boolean {
        if (alreadyAutoOpenedOnce || chatInputVisible || chatSendInFlight || chatPanelOpeningInFlight) return false
        if (modalBlocking || !audioReady || isWakeTestSession || sessionDetailsDismissInFlight) return false
        return farewellMode != ChatMessageMode.OFF
    }

    val TRANSIENT_CHAT_FAILURES: Set<String> = setOf(
        "opening_in_flight",
        "modal_blocking",
        "chat_input_disabled",
        "input_disabled"
    )

    fun isTransientChatFailure(result: String): Boolean = result in TRANSIENT_CHAT_FAILURES

    fun canAttemptGreeting(
        alreadySent: Boolean,
        chatSendInFlight: Boolean,
        modalBlocking: Boolean,
        audioReady: Boolean,
        greetingAttempts: Int,
        lastAttemptMillis: Long,
        nowMillis: Long,
        chatPanelOpeningInFlight: Boolean = false,
        sessionDetailsDismissInFlight: Boolean = false
    ): Boolean {
        if (alreadySent || chatSendInFlight || modalBlocking || !audioReady) return false
        if (chatPanelOpeningInFlight || sessionDetailsDismissInFlight) return false
        if (greetingAttempts >= MAX_GREETING_ATTEMPTS) return false
        if (lastAttemptMillis > 0L && nowMillis - lastAttemptMillis < GREETING_MIN_INTERVAL_MILLIS) return false
        return true
    }

    fun shouldClickAudio(
        audioState: String,
        audioAttempts: Int,
        lastAudioTapMillis: Long,
        nowMillis: Long
    ): Boolean {
        if (audioState == "connected_listen_only" || audioState == "connecting") return false
        if (audioAttempts >= MAX_AUDIO_CLICK_ATTEMPTS) return false
        if (lastAudioTapMillis > 0L && nowMillis - lastAudioTapMillis < AUDIO_CLICK_MIN_INTERVAL_MILLIS) return false
        return true
    }

    fun effectiveElapsedMillis(
        startedAtMillis: Long,
        nowMillis: Long,
        totalPausedMillis: Long,
        pausedSinceMillis: Long
    ): Long {
        if (startedAtMillis <= 0L) return 0L
        val activePause = if (pausedSinceMillis > 0L) {
            (nowMillis - pausedSinceMillis).coerceAtLeast(0L)
        } else {
            0L
        }
        val rawElapsed = (nowMillis - startedAtMillis).coerceAtLeast(0L)
        return (rawElapsed - totalPausedMillis.coerceAtLeast(0L) - activePause).coerceAtLeast(0L)
    }

    fun shouldReloadEmptyInteractiveBbb(
        effectiveElapsedMillis: Long,
        readyState: String,
        childCount: Int,
        alreadyReloaded: Boolean
    ): Boolean {
        if (alreadyReloaded) return false
        if (effectiveElapsedMillis < BBB_EMPTY_RELOAD_MILLIS) return false
        return readyState == "interactive" && childCount <= 1
    }

    fun shouldRecordWakeTestTimeoutFailure(
        startedAtMillis: Long,
        nowMillis: Long,
        greetingAttemptsExhausted: Boolean,
        audioAttemptsExhausted: Boolean,
        timeoutMillis: Long = WAKE_TEST_TIMEOUT_MILLIS
    ): Boolean {
        if (greetingAttemptsExhausted || audioAttemptsExhausted) return true
        if (startedAtMillis <= 0L) return false
        return (nowMillis - startedAtMillis).coerceAtLeast(0L) >= timeoutMillis
    }

    fun isEchoMessage(
        incomingText: String,
        lastSentTextNorm: String,
        lastSentAtMillis: Long,
        nowMillis: Long
    ): Boolean {
        if (lastSentTextNorm.isBlank() || lastSentAtMillis <= 0L) return false
        val elapsed = nowMillis - lastSentAtMillis
        if (elapsed !in 0L..ECHO_GUARD_MILLIS) return false
        return PersianTextUtils.normalizePersianForMatch(incomingText) == lastSentTextNorm
    }

    fun shouldFailOnSslError(errorUrl: String, mainUrl: String): Boolean {
        if (errorUrl.isBlank()) return true
        val mainHost = extractHostLower(mainUrl)
        if (mainHost.isBlank()) return true
        val errorHost = extractHostLower(errorUrl)
        if (errorHost.isBlank()) return true
        return errorHost == mainHost
    }

    fun extractHostLower(url: String): String = runCatching {
        java.net.URI(url).host.orEmpty().trim().lowercase()
    }.getOrDefault("")
}
