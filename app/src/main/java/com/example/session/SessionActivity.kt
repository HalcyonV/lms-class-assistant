package com.example.session

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Color as AndroidColor
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.http.SslError
import android.os.Build
import android.os.Bundle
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
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.lifecycleScope
import com.example.LmsAssistantApp
import com.example.domain.DiagnosticSnapshot
import com.example.domain.LateGreetingDecision
import com.example.domain.LateJoinGreetingController
import com.example.domain.LmsUrlPolicy
import com.example.domain.LogCategory
import com.example.domain.OngoingSessionPolicy
import com.example.domain.MessageDecision
import com.example.domain.MessageKind
import com.example.domain.MessageTriggerEngine
import com.example.domain.QuickCommentsDefaults
import com.example.domain.SessionStatus
import com.example.domain.UserAttendanceStatus
import com.example.network.WebViewSessionPrepResult
import com.example.scheduler.ClassScheduler
import com.example.scheduler.WakeTestStatus
import com.example.service.ClassAssistantService
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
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

    private var webViewRef: WebView? = null
    private var triggerEngine: MessageTriggerEngine? = null
    private var classId: String = ""
    private var classTitle: String = "کلاس آنلاین LMS"
    private var joinUrl: String = ""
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
    private var pageFinishedOnce = false
    private var audioAttempts = 0
    private var lastAudioTapMillis = 0L
    private var lastGreetingAttemptMillis = 0L
    private var chatSendInFlight = false
    private var chatPanelAutoOpenedOnce = false
    private val pendingAutoMessages = ArrayDeque<MessageDecision.Send>()
    private var sessionDetailsDismissInFlight = false
    private var detectedBbbDom = false
    private var waitingRoomActive = false
    private var waitingSinceMillis = 0L
    private var lastWaitingReloadMillis = 0L
    private var wakeTestAudioDone = false
    private var wakeTestModalClosed = false
    private var wakeTestModalSawNone = false
    private var wakeTestGreetingSent = false
    private var wakeTestOutcomeRecorded = false
    private val classEndDetector = ClassEndDetector()
    private var sessionClosedCleanly = false
    private val completedReasonState = mutableStateOf<String?>(null)
    private var confirmBeforeQuickComment = true
    private val quickCommentConfirmController = QuickCommentConfirmController()
    private val pendingQuickConfirmState = mutableStateOf<PendingQuickComment?>(null)
    private val lateJoinGreetingController = LateJoinGreetingController()
    private val lateGreetingPromptVisibleState = mutableStateOf(false)

    private fun isWakeTestSession(): Boolean = classId == ClassScheduler.WAKE_TEST_CLASS_ID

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
        val app = application as LmsAssistantApp
        isLateJoin = resolveIsLateJoin(intent, startTimeMillis, app.container.lmsClient.serverClock)
        triggerEngine = MessageTriggerEngine(classId, endTimeMillis)

        lifecycleScope.launch {
            prepareAndLoadSession(app)
        }

        lifecycleScope.launch {
            app.container.settingsStore.settingsFlow.collect { latest ->
                quickCommentsState.value = latest.quickComments
                confirmBeforeQuickComment = latest.confirmBeforeQuickComment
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
                    val readyToLoad by readyToLoadState
                    val currentUrl by currentUrlState
                    val showAudioRetry by showAudioRetryState
                    val quickComments by quickCommentsState
                    val quickChipStatuses by quickChipStatusesState
                    val quickFeedback by quickFeedbackState
                    val quickFeedbackIsError by quickFeedbackIsErrorState
                    val isNetworkOffline by isNetworkOfflineState

                    LaunchedEffect(quickFeedback) {
                        if (quickFeedback != null) {
                            delay(3_000L)
                            quickFeedbackState.value = null
                        }
                    }

                    // Active room monitor: confirms real BBB entry, listen-only audio, opens mobile chat once for greeting,
                    // checks for stuck blank/dark screen timeout, and monitors end-of-class trigger.
                    LaunchedEffect(readyToLoad) {
                        if (!readyToLoad) return@LaunchedEffect
                        while (true) {
                            delay(2_500L)
                            val wv = webViewRef ?: continue
                            if (sessionClosedCleanly || errorState.value != null) continue

                            val activeUrl = currentUrlState.value.ifBlank { wv.url.orEmpty() }
                            val onBbbByUrl = isBigBlueButtonUrl(activeUrl)

                            val inspection = inspectRoom(wv)
                            val nowTick = System.currentTimeMillis()
                            when (val endState = classEndDetector.evaluate(
                                inspection = inspection,
                                currentUrl = activeUrl,
                                isNetworkOffline = isNetworkOfflineState.value,
                                nowMillis = nowTick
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
                                val waitingLabel = SessionUiProgress.buildWaitingEntryLabel(startTimeMillis)
                                val enteringWaiting = !waitingRoomActive
                                waitingRoomActive = true
                                if (waitingSinceMillis == 0L) waitingSinceMillis = nowTick
                                if (lastWaitingReloadMillis == 0L) lastWaitingReloadMillis = nowTick
                                loadStartedMillis = 0L
                                lastConsoleError = ""
                                showLoadingOverlayState.value = false
                                showTopProgressState.value = false
                                if (progressState.value.entryStatus != SessionStepStatus.PENDING ||
                                    progressState.value.entryLabel != waitingLabel
                                ) {
                                    updateEntryStep(SessionStepStatus.PENDING, waitingLabel)
                                }
                                if (enteringWaiting) {
                                    ClassAssistantService.updateStatus(this@SessionActivity, waitingLabel)
                                    logEvent(LogCategory.SESSION, "$waitingLabel — منتظر باز شدن اتاق کلاس (با بررسی خودکار دوره‌ای).")
                                }
                                // Keep the server's own 50s auto-refresh intact, with a gentle 65s reload fallback
                                if (nowTick - lastWaitingReloadMillis >= 65_000L &&
                                    LmsUrlPolicy.isAllowedSessionUrl(joinUrl, extraAllowedHost)
                                ) {
                                    lastWaitingReloadMillis = nowTick
                                    logEvent(LogCategory.SESSION, "بررسی مجدد لینک جلسه در صفحه انتظار...")
                                    wv.loadUrl(joinUrl)
                                }
                                continue
                            } else if (waitingRoomActive) {
                                waitingRoomActive = false
                                waitingSinceMillis = 0L
                                lastWaitingReloadMillis = 0L
                                loadStartedMillis = nowTick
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
                                detectedBbbDom = true
                                showLoadingOverlayState.value = false
                                showTopProgressState.value = false
                                updateEntryStep(SessionStepStatus.DONE)
                                ClassAssistantService.updateStatus(
                                    this@SessionActivity,
                                    "وارد کلاس شدی • تنها شنونده"
                                )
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

                            if (!inspection.inMeeting && loadStartedMillis > 0L && System.currentTimeMillis() - loadStartedMillis >= 55_000L) {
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
                                    "صفحه جلسه پس از ۵۵ ثانیه خالی ماند.\n$diagLine"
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

                            if (!detectedBbbDom && !onBbbByUrl) continue

                            // --- Audio Watchdog (confirmed listen-only, NO refresh on silence) ---
                            updateAudioFromInspection(wv, inspection)

                            // --- Close «جزئیات جلسه» strictly after entering & joining audio (or if audio disabled/failed), verify closure, and re-close if it reappears ---
                            val audioReadyForModalDismiss = inspection.audioState == "connected_listen_only" ||
                                progressState.value.audioStatus == SessionStepStatus.DONE ||
                                !joinAudioEnabled ||
                                progressState.value.audioStatus == SessionStepStatus.FAILED
                            if (inspection.inMeeting && audioReadyForModalDismiss && !sessionDetailsDismissInFlight) {
                                dismissSessionDetailsAndVerify(wv)
                            }

                            // --- Chat observer & one-time greeting (opens mobile side panel automatically) ---
                            if (inspection.inMeeting) {
                                if (inspection.chatInputVisible) {
                                    wv.evaluateJavascript(BbbAutomationScripts.INSTALL_CHAT_OBSERVER_JS, null)
                                } else if (greetingEnabled &&
                                    audioReadyForModalDismiss &&
                                    (!isLateJoin || lateJoinGreetingController.isApproved()) &&
                                    !chatPanelAutoOpenedOnce &&
                                    !chatSendInFlight &&
                                    progressState.value.closingStatus != SessionStepStatus.DONE
                                ) {
                                    chatPanelAutoOpenedOnce = true
                                    lifecycleScope.launch {
                                        if (webViewRef === wv) {
                                            ensureMobileChatPanelOpen(wv)
                                        }
                                    }
                                }
                                val now = System.currentTimeMillis()
                                val serverNow = app.container.lmsClient.serverClock.adjustedNowMillis()
                                if (!isWakeTestSession() && startTimeMillis > 0L && app.container.lmsClient.serverClock.isSynced()) {
                                    isLateJoin = OngoingSessionPolicy.isLateJoin(startTimeMillis, serverNow)
                                }
                                val greetingAlreadyDone =
                                    progressState.value.greetingStatus == SessionStepStatus.DONE ||
                                        triggerEngine?.isGreetingSent() == true
                                if (greetingEnabled && !greetingAlreadyDone && !chatSendInFlight) {
                                    when (lateJoinGreetingController.evaluateOnConnected(
                                        isLateJoin = isLateJoin,
                                        greetingEnabled = greetingEnabled,
                                        alreadySent = greetingAlreadyDone,
                                        sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                    )) {
                                        LateGreetingDecision.AUTO_SEND,
                                        LateGreetingDecision.SEND_ONCE -> {
                                            if (now - lastGreetingAttemptMillis >= 8_000L) {
                                                val decision = triggerEngine?.onSessionConnected(greetingEnabled)
                                                if (decision is MessageDecision.Send) {
                                                    lastGreetingAttemptMillis = now
                                                    sendAutoMessageWithPanelOpen(decision)
                                                }
                                            }
                                        }
                                        LateGreetingDecision.PROMPT_USER -> {
                                            if (audioReadyForModalDismiss) {
                                                lateGreetingPromptVisibleState.value = true
                                            }
                                        }
                                        LateGreetingDecision.SKIP,
                                        LateGreetingDecision.WAIT -> Unit
                                    }
                                }

                                val endDecision = triggerEngine?.onClockTick(serverNow, greetingEnabled)
                                if (endDecision is MessageDecision.Send && !chatSendInFlight) {
                                    sendAutoMessageWithPanelOpen(endDecision)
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
                            }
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
                            SessionCompletedOverlay(
                                reasonText = completedReason.orEmpty()
                            )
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
                                                loadStartedMillis = System.currentTimeMillis()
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
                                            loadStartedMillis = System.currentTimeMillis()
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
                        AlertDialog(
                            onDismissRequest = {
                                quickCommentConfirmController.onCancel()
                                pendingQuickConfirmState.value = null
                            },
                            title = { Text("تأیید ارسال کامنت") },
                            text = {
                                Column {
                                    Text(
                                        text = "آیا این پیام در چت کلاس ارسال شود؟",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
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
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        val action = quickCommentConfirmController.onConfirm(
                                            sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                        )
                                        pendingQuickConfirmState.value = null
                                        if (action is QuickCommentAction.SendNow) {
                                            sendQuickComment(action.chipIndex, action.text)
                                        }
                                    },
                                    modifier = Modifier.testTag("quick_comment_confirm_send")
                                ) {
                                    Text("ارسال")
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = {
                                        quickCommentConfirmController.onCancel()
                                        pendingQuickConfirmState.value = null
                                    },
                                    modifier = Modifier.testTag("quick_comment_confirm_cancel")
                                ) {
                                    Text("انصراف")
                                }
                            },
                            modifier = Modifier.testTag("quick_comment_confirm_dialog")
                        )
                    }

                    val showLateGreetingPrompt by lateGreetingPromptVisibleState
                    if (showLateGreetingPrompt && activeConfirm == null && completedReason == null && !sessionClosedCleanly) {
                        AlertDialog(
                            onDismissRequest = {
                                lateJoinGreetingController.onDecline()
                                lateGreetingPromptVisibleState.value = false
                                progressState.value = progressState.value.copy(
                                    greetingStatus = SessionStepStatus.DISABLED,
                                    greetingLabel = "سلام ارسال نشد (انتخاب شما)"
                                )
                                logEvent(LogCategory.MESSAGE, "ورود دیرهنگام: به انتخاب شما سلام ارسال نشد.")
                            },
                            title = { Text("ورود دیرهنگام — سلام بدم؟") },
                            text = {
                                Column {
                                    Text(
                                        text = "بیشتر از ۱۰ دقیقه از شروع کلاس گذشته است. سلام خودکار ارسال نمی‌شود و پیش‌فرض «نه» است. آیا این پیام در چت کلاس ارسال شود؟",
                                        style = MaterialTheme.typography.bodyMedium
                                    )
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(top = 10.dp)
                                    ) {
                                        Text(
                                            text = "«${MessageTriggerEngine.GREETING_MESSAGE}»",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(12.dp)
                                        )
                                    }
                                }
                            },
                            confirmButton = {
                                Button(
                                    onClick = {
                                        lateJoinGreetingController.onDecline()
                                        lateGreetingPromptVisibleState.value = false
                                        progressState.value = progressState.value.copy(
                                            greetingStatus = SessionStepStatus.DISABLED,
                                            greetingLabel = "سلام ارسال نشد (انتخاب شما)"
                                        )
                                        logEvent(LogCategory.MESSAGE, "ورود دیرهنگام: به انتخاب شما سلام ارسال نشد.")
                                    },
                                    modifier = Modifier.testTag("late_greeting_confirm_skip")
                                ) {
                                    Text("نه (ارسال نشود)")
                                }
                            },
                            dismissButton = {
                                TextButton(
                                    onClick = {
                                        val approved = lateJoinGreetingController.onApprove(
                                            sessionClosed = sessionClosedCleanly || classEndDetector.isConfirmed()
                                        )
                                        lateGreetingPromptVisibleState.value = false
                                        if (approved) {
                                            val decision = triggerEngine?.onSessionConnected(greetingEnabled)
                                            if (decision is MessageDecision.Send) {
                                                lastGreetingAttemptMillis = app.container.lmsClient.serverClock.adjustedNowMillis()
                                                sendAutoMessageWithPanelOpen(decision)
                                            }
                                        }
                                    },
                                    modifier = Modifier.testTag("late_greeting_confirm_send")
                                ) {
                                    Text("بله، ارسال سلام")
                                }
                            },
                            modifier = Modifier.testTag("late_greeting_confirm_dialog")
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
        if (newJoinUrl.isBlank()) return
        // Tapping the ongoing notification for the same class should not reload the room
        if (newClassId == classId && newJoinUrl == joinUrl) return

        classId = newClassId
        classTitle = intent.getStringExtra(ClassScheduler.EXTRA_CLASS_TITLE) ?: "کلاس آنلاین LMS"
        joinUrl = newJoinUrl
        startTimeMillis = intent.getLongExtra(ClassScheduler.EXTRA_START_TIME, 0L)
        endTimeMillis = intent.getLongExtra(ClassScheduler.EXTRA_END_TIME, 0L)
        isManualMode = intent.getBooleanExtra(ClassScheduler.EXTRA_MANUAL_MODE, false)
        val app = application as LmsAssistantApp
        isLateJoin = resolveIsLateJoin(intent, startTimeMillis, app.container.lmsClient.serverClock)
        triggerEngine = MessageTriggerEngine(classId, endTimeMillis)
        classEndDetector.reset()
        sessionClosedCleanly = false
        completedReasonState.value = null
        pendingAutoMessages.clear()
        lateJoinGreetingController.reset(isLateJoin)
        lateGreetingPromptVisibleState.value = false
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
        if (isWakeTestSession() &&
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
            ClassScheduler.recordWakeTestOutcome(this, WakeTestStatus.FAILED, detail)
            val app = applicationContext as? LmsAssistantApp
            val title = classTitle
            CoroutineScope(Dispatchers.IO).launch {
                app?.container?.repository?.log(LogCategory.ERROR, "نتیجه تست بیدار شدن: $detail", classTitle = title)
            }
        }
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

        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                runOnUiThread {
                    val wasOffline = isNetworkOfflineState.value
                    isNetworkOfflineState.value = false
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

        val now = System.currentTimeMillis()
        if (now - lastAudioTapMillis < 3_000L) return

        if (audioAttempts >= 6) {
            updateAudioStep(SessionStepStatus.FAILED)
            showAudioRetryState.value = true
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
                "already_connected" -> updateAudioStep(SessionStepStatus.DONE)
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
        ClassScheduler.recordWakeTestOutcome(this, WakeTestStatus.SUCCEEDED, detail)
        logEvent(LogCategory.SESSION, "نتیجه تست بیدار شدن: $detail")
    }

    /**
     * Opens the mobile BBB Public Chat side panel step-by-step if collapsed,
     * then returns true once #message-input is visible and ready.
     */
    private suspend fun ensureMobileChatPanelOpen(wv: WebView): Boolean {
        repeat(4) {
            val res = evalJsString(wv, BbbAutomationScripts.OPEN_CHAT_PANEL_JS)
            if (res == "already_open") {
                wv.evaluateJavascript(BbbAutomationScripts.INSTALL_CHAT_OBSERVER_JS, null)
                return true
            }
            if (res == "clicked_users_drawer" || res == "clicked_public_chat") {
                delay(550L)
            } else {
                delay(350L)
            }
        }
        return evalJsString(wv, BbbAutomationScripts.CHECK_CHAT_READY_JS) == "ready"
    }

    /**
     * Sends a message (greeting / closing / quick comment) after ensuring the mobile chat panel is open,
     * and verifies delivery by checking if the message appeared in chat or cleared the input.
     */
    private suspend fun sendMessageViaOpenChat(wv: WebView, text: String): String {
        val panelOpened = ensureMobileChatPanelOpen(wv)
        if (!panelOpened) return "panel_closed"

        val sendRes = evalJsString(wv, BbbAutomationScripts.buildSendChatMessageJs(text))
        if (sendRes != "clicked_send" && sendRes != "pressed_enter") {
            return sendRes
        }
        delay(450L)
        return evalJsString(wv, BbbAutomationScripts.buildVerifyChatMessageSentJs(text))
    }

    private fun sendAutoMessageWithPanelOpen(decision: MessageDecision.Send) {
        if (sessionClosedCleanly || classEndDetector.isConfirmed()) {
            return
        }
        val wv = webViewRef
        if (wv == null) {
            triggerEngine?.rollbackUnsent(decision.kind)
            return
        }
        if (chatSendInFlight) {
            // Never drop a triggered greeting or closing message if another send is in flight
            if (pendingAutoMessages.none { it.kind == decision.kind }) {
                pendingAutoMessages.addLast(decision)
            }
            return
        }
        chatSendInFlight = true
        if (decision.kind == MessageKind.GREETING) {
            updateGreetingStep(SessionStepStatus.IN_PROGRESS)
        }

        lifecycleScope.launch {
            try {
                if (sessionClosedCleanly || classEndDetector.isConfirmed()) return@launch
                val result = sendMessageViaOpenChat(wv, decision.text)
                if (sessionClosedCleanly || classEndDetector.isConfirmed()) return@launch
                val verified = (result == "verified_in_list" || result == "verified_cleared")
                val app = application as LmsAssistantApp
                if (verified) {
                    when (decision.kind) {
                        MessageKind.GREETING -> {
                            updateGreetingStep(SessionStepStatus.DONE)
                            if (!isWakeTestSession()) {
                                app.container.repository.markGreetingSent(classId)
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
                        MessageKind.CLOSING_BY_CHAT,
                        MessageKind.CLOSING_BY_TIME -> {
                            progressState.value = progressState.value.copy(
                                closingStatus = SessionStepStatus.DONE,
                                closingLabel = "خسته نباشید ارسال شد"
                            )
                            if (!isWakeTestSession()) {
                                // Sending closing message is a user chat flag ONLY; never marks class ended on server.
                                app.container.repository.markClosingSent(classId)
                            }
                            ClassAssistantService.updateStatus(
                                this@SessionActivity,
                                "پیام «${decision.text}» ارسال شد",
                                closingSent = true
                            )
                        }
                    }
                    app.container.repository.log(
                        LogCategory.MESSAGE,
                        "ارسال تأییدشده پیام «${decision.text}» ($result)",
                        classTitle = classTitle
                    )
                } else {
                    when (decision.kind) {
                        MessageKind.GREETING -> updateGreetingStep(SessionStepStatus.FAILED)
                        MessageKind.CLOSING_BY_CHAT,
                        MessageKind.CLOSING_BY_TIME -> {
                            progressState.value = progressState.value.copy(
                                closingStatus = SessionStepStatus.FAILED,
                                closingLabel = "خسته نباشید ارسال نشد"
                            )
                        }
                    }
                    triggerEngine?.rollbackUnsent(decision.kind)
                    logEvent(LogCategory.ERROR, "ارسال پیام «${decision.text}» تأیید نشد (وضعیت: $result).")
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
        sendAutoMessageWithPanelOpen(next)
    }

    private fun completeSessionCleanly(reasonFa: String) {
        if (sessionClosedCleanly) return
        sessionClosedCleanly = true
        triggerEngine?.markSessionClosed()
        pendingAutoMessages.clear()
        quickCommentConfirmController.onSessionClosed()
        pendingQuickConfirmState.value = null
        lateJoinGreetingController.onSessionClosed()
        lateGreetingPromptVisibleState.value = false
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
                ClassScheduler.recordWakeTestOutcome(this, WakeTestStatus.FAILED, detail)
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
                val result = sendMessageViaOpenChat(wv, clean)
                val verified = (result == "verified_in_list" || result == "verified_cleared")
                if (verified) {
                    updateChipStatus(chipIndex, QuickChipStatus.SENT)
                    setQuickFeedback("ارسال شد: «$clean»", isError = false)
                    val app = application as LmsAssistantApp
                    if (clean == MessageTriggerEngine.GREETING_MESSAGE) {
                        updateGreetingStep(SessionStepStatus.DONE)
                        triggerEngine?.restoreFlags(greetingAlreadySent = true, closingAlreadySent = false)
                        app.container.repository.markGreetingSent(classId)
                    } else if (clean == MessageTriggerEngine.CLOSING_MESSAGE) {
                        progressState.value = progressState.value.copy(
                            closingStatus = SessionStepStatus.DONE,
                            closingLabel = "خسته نباشید ارسال شد"
                        )
                        triggerEngine?.restoreFlags(greetingAlreadySent = false, closingAlreadySent = true)
                        app.container.repository.markClosingSent(classId)
                    }
                    app.container.repository.log(
                        LogCategory.MESSAGE,
                        "ارسال سریع تأییدشده: «$clean» ($result)",
                        classTitle = classTitle
                    )
                } else {
                    updateChipStatus(chipIndex, QuickChipStatus.FAILED)
                    val reason = if (result == "panel_closed") "پنل چت باز نشد" else "ارسال نشد"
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
        quickCommentConfirmController.onSessionClosed()
        pendingQuickConfirmState.value = null
        lateJoinGreetingController.onSessionClosed()
        lateGreetingPromptVisibleState.value = false
        val staleWv = webViewRef
        webViewRef = null
        lastLoadedUrlInFactory = ""
        staleWv?.post { destroyWebViewSafely(staleWv) }
        showLoadingOverlayState.value = false
        showTopProgressState.value = false
        errorStepState.value = step
        errorState.value = message
        updateEntryStep(SessionStepStatus.FAILED)
        val safeUrl = BbbWebViewConfig.redactSensitiveUrl(url)
        if (isWakeTestSession() && !wakeTestOutcomeRecorded) {
            wakeTestOutcomeRecorded = true
            ClassScheduler.recordWakeTestOutcome(
                context = this,
                status = WakeTestStatus.FAILED,
                detailFa = "ناموفق در مرحله «$step»: $message"
            )
        }
        logEvent(LogCategory.ERROR, "مرحله «$step»: $message" + if (safeUrl.isNotBlank()) " | $safeUrl" else "")
        val app = application as LmsAssistantApp
        app.container.recordDiagnostic(
            DiagnosticSnapshot(
                timestampMillis = System.currentTimeMillis(),
                stageFa = step,
                loginResultFa = "انجام شد",
                entryUrls = if (safeUrl.isNotBlank()) listOf(safeUrl) else emptyList(),
                errorDetail = message
            )
        )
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
            databaseEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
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
            // Use modern desktop Chrome UA (minimum Chrome 134) so BigBlueButton accepts the browser
            // as modern desktop Chrome and diagnostics report the exact applied WebView UA
            val resolvedUa = BbbWebViewConfig.buildDesktopChromeUserAgent(userAgentString)
            userAgentString = resolvedUa
            appliedUserAgent = userAgentString
        }

        webView.addJavascriptInterface(
            object {
                @JavascriptInterface
                fun onChatMessage(messageId: String?, senderName: String?, text: String?) {
                    val safeText = text.orEmpty()
                    val safeSender = senderName.orEmpty()
                    runOnUiThread {
                        if (sessionClosedCleanly || classEndDetector.isConfirmed()) return@runOnUiThread
                        val decision = triggerEngine?.onChatMessageReceived(
                            messageId = messageId,
                            senderName = safeSender,
                            text = safeText,
                            isSelf = false,
                            greetingEnabled = greetingEnabled
                        )
                        if (decision is MessageDecision.Send) {
                            sendAutoMessageWithPanelOpen(decision)
                        }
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
                    val hostHint = runCatching { android.net.Uri.parse(url).host }.getOrNull().orEmpty()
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
                val hostHint = runCatching { android.net.Uri.parse(safeUrl).host }.getOrNull().orEmpty()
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
                // Strictly refuse invalid TLS certificates; never bypass SSL errors
                handler?.cancel()
                val primaryCode = error?.primaryError ?: -1
                val badUrl = BbbWebViewConfig.redactSensitiveUrl(error?.url.orEmpty().ifBlank { currentUrlState.value })
                failSession(
                    step = "گواهی امنیتی سرور جلسه (SSL)",
                    message = "اتصال امن HTTPS به سرور جلسه تأیید نشد (کد خطا: $primaryCode).",
                    url = badUrl
                )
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
        waitingRoomActive = false
        waitingSinceMillis = 0L
        lastWaitingReloadMillis = 0L
        pageFinishedOnce = false
        lastLoadedUrlInFactory = ""
        audioAttempts = 0
        lastAudioTapMillis = 0L
        lastGreetingAttemptMillis = 0L
        chatSendInFlight = false
        chatPanelAutoOpenedOnce = false
        pendingAutoMessages.clear()
        quickCommentConfirmController.onSessionClosed()
        pendingQuickConfirmState.value = null
        lateJoinGreetingController.reset(isLateJoin)
        lateGreetingPromptVisibleState.value = false
        classEndDetector.reset()
        sessionClosedCleanly = false
        completedReasonState.value = null
        sessionDetailsDismissInFlight = false
        wakeTestAudioDone = false
        wakeTestModalClosed = false
        wakeTestModalSawNone = false
        wakeTestGreetingSent = false
        wakeTestOutcomeRecorded = false
        quickChipStatusesState.value = emptyMap()

        val settings = app.container.settingsStore.getCurrent()
        // Explicit wake-up test always verifies full pipeline (listen-only audio + modal close + greeting)
        greetingEnabled = if (isWakeTestSession()) true else settings.greetingEnabled
        joinAudioEnabled = if (isWakeTestSession()) true else settings.joinAudioEnabled
        confirmBeforeQuickComment = settings.confirmBeforeQuickComment
        extraAllowedHost = settings.extraBbbHost
        quickCommentsState.value = settings.quickComments

        val persisted = if (isWakeTestSession()) null else app.container.repository.getSessionById(classId)
        val greetDone = persisted?.greetingSent == true
        val closeDone = persisted?.closingSent == true
        if (persisted != null) {
            triggerEngine?.restoreFlags(greetDone, closeDone)
        }
        if (isWakeTestSession()) {
            ClassScheduler.recordWakeTestOutcome(
                context = this,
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

        loadingTitleState.value = "در حال باز کردن صفحه جلسه..."
        loadingDetailState.value = BbbWebViewConfig.redactSensitiveUrl(joinUrl)
        app.container.repository.updateUserAttendance(
            classId,
            UserAttendanceStatus.ACTIVE_LISTENING,
            SessionStatus.ACTIVE_LISTENING
        )
        loadStartedMillis = System.currentTimeMillis()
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
