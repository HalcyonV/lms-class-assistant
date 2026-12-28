package com.example.ui

import android.annotation.SuppressLint
import android.view.ViewGroup
import android.net.http.SslError
import android.webkit.CookieManager
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.domain.LmsUrlPolicy
import com.example.network.LmsSessionClient
import org.json.JSONTokener

@Composable
fun LmsLoginDialog(
    onDismiss: () -> Unit,
    onSubmit: (username: String, password: String) -> Unit,
    onOpenWebViewLogin: () -> Unit
) {
    var username by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }

    NimkatAlertDialog(
        title = "ورود به داشبورد LMS",
        icon = Icons.Filled.Lock,
        onDismissRequest = onDismiss,
        confirmText = "ورود",
        onConfirm = { onSubmit(username, password) },
        confirmEnabled = username.isNotBlank() && password.isNotEmpty(),
        confirmModifier = Modifier.testTag("login_submit_button"),
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "اطلاعات ورود فقط رمزنگاری‌شده روی همین گوشی ذخیره می‌شود.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedTextField(
                    value = username,
                    onValueChange = { username = it },
                    label = { Text("نام کاربری LMS") },
                    singleLine = true,
                    shape = NimkatDialogDefaults.FieldShape,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_username_input")
                )
                OutlinedTextField(
                    value = password,
                    onValueChange = { password = it },
                    label = { Text("رمز عبور") },
                    singleLine = true,
                    shape = NimkatDialogDefaults.FieldShape,
                    visualTransformation = if (passwordVisible) VisualTransformation.None else PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                if (passwordVisible) Icons.Filled.VisibilityOff else Icons.Filled.Visibility,
                                contentDescription = if (passwordVisible) "مخفی کردن رمز" else "نمایش رمز"
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("login_password_input")
                )
                TextButton(
                    onClick = onOpenWebViewLogin,
                    shape = NimkatDialogDefaults.ButtonShape,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("switch_to_webview_login_button")
                ) {
                    Text("ورود از صفحه LMS")
                }
            }
        }
    )
}

/**
 * Full-screen official WebView login helper restricted strictly to https://lms3.ui.ac.ir.
 * Starts at the LMS dashboard `/` (NOT `/pages/calendar/`) because the calendar requires an active session.
 * When the user clicks «استخراج برنامه», if not yet on `/pages/calendar/`, it automatically navigates
 * there in the same authenticated WebView session and extracts the calendar HTML upon load.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebViewLoginDialog(
    onDismiss: () -> Unit,
    onCalendarHtmlCaptured: (String) -> Unit,
    onOpenSessionUrl: (String) -> Unit = {}
) {
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var currentUrl by remember { mutableStateOf(LmsUrlPolicy.OFFICIAL_DASHBOARD_URL) }
    var pendingAutoExtract by remember { mutableStateOf(false) }
    var statusNote by remember {
        mutableStateOf("وارد شوید و سپس «استخراج برنامه» را بزنید.")
    }

    fun extractHtmlNow(wv: WebView?) {
        wv?.evaluateJavascript("document.documentElement.outerHTML") { raw ->
            val unescaped = runCatching {
                JSONTokener(raw ?: "\"\"").nextValue() as? String
            }.getOrNull().orEmpty()
            if (unescaped.isNotBlank()) {
                flushLoginCookiesSafely()
                statusNote = "در حال تحلیل برنامه کلاس‌ها..."
                onCalendarHtmlCaptured(unescaped)
            } else {
                statusNote = "خطا: محتوای HTML صفحه خالی بود. مطمئن شوید صفحه کامل بارگذاری شده است."
            }
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            flushLoginCookiesSafely()
            destroyLoginWebViewSafely(webViewRef)
            webViewRef = null
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize()) {
                Surface(
                    color = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = onDismiss) {
                                Icon(Icons.Filled.Close, contentDescription = "بستن")
                            }
                            Column {
                                Text(
                                    "ورود از صفحه LMS",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }

                AndroidView(
                    modifier = Modifier.weight(1f),
                    factory = { ctx ->
                        WebView(ctx).apply {
                            isFocusable = true
                            isFocusableInTouchMode = true
                            isClickable = true
                            settings.javaScriptEnabled = true
                            settings.domStorageEnabled = true
                            settings.allowFileAccess = false
                            settings.allowContentAccess = false
                            settings.mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                            settings.setSupportMultipleWindows(true)
                            settings.javaScriptCanOpenWindowsAutomatically = true
                            CookieManager.getInstance().setAcceptCookie(true)
                            webChromeClient = object : WebChromeClient() {
                                override fun onPermissionRequest(request: PermissionRequest?) {
                                    request?.deny()
                                }

                                override fun onCreateWindow(
                                    view: WebView?,
                                    isDialog: Boolean,
                                    isUserGesture: Boolean,
                                    resultMsg: android.os.Message?
                                ): Boolean {
                                    val transport = resultMsg?.obj as? WebView.WebViewTransport ?: return false
                                    var cleanedUp = false
                                    val tempWv = WebView(ctx).apply {
                                        webViewClient = object : WebViewClient() {
                                            override fun shouldOverrideUrlLoading(v: WebView?, req: WebResourceRequest?): Boolean {
                                                val targetUrl = req?.url?.toString().orEmpty()
                                                if (isSessionEntryUrl(targetUrl)) {
                                                    flushLoginCookiesSafely()
                                                    onOpenSessionUrl(targetUrl)
                                                } else if (LmsUrlPolicy.isOfficialLmsCredentialUrl(targetUrl)) {
                                                    view?.loadUrl(targetUrl)
                                                }
                                                if (!cleanedUp) {
                                                    cleanedUp = true
                                                    v?.post { destroyLoginWebViewSafely(v) }
                                                }
                                                return true
                                            }

                                            override fun onReceivedSslError(
                                                v: WebView?,
                                                handler: SslErrorHandler?,
                                                error: SslError?
                                            ) {
                                                handleLoginWebViewSslError(handler) { msg ->
                                                    statusNote = msg
                                                }
                                                if (!cleanedUp) {
                                                    cleanedUp = true
                                                    v?.post { destroyLoginWebViewSafely(v) }
                                                }
                                            }

                                            override fun onRenderProcessGone(v: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                                if (!cleanedUp) {
                                                    cleanedUp = true
                                                    v?.post { destroyLoginWebViewSafely(v) }
                                                }
                                                return true
                                            }
                                        }
                                    }
                                    tempWv.postDelayed({
                                        if (!cleanedUp) {
                                            cleanedUp = true
                                            destroyLoginWebViewSafely(tempWv)
                                        }
                                    }, 5_000L)
                                    transport.webView = tempWv
                                    resultMsg.sendToTarget()
                                    return true
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    val url = request?.url?.toString().orEmpty()
                                    if (isSessionEntryUrl(url)) {
                                        flushLoginCookiesSafely()
                                        onOpenSessionUrl(url)
                                        return true
                                    }
                                    return !LmsUrlPolicy.isOfficialLmsCredentialUrl(url)
                                }

                                override fun onPageFinished(view: WebView?, url: String?) {
                                    if (!url.isNullOrBlank()) currentUrl = url
                                    flushLoginCookiesSafely()
                                    if (pendingAutoExtract && url?.contains("/pages/calendar") == true) {
                                        pendingAutoExtract = false
                                        statusNote = "صفحه تقویم بارگذاری شد؛ در حال خواندن جلسات..."
                                        view?.postDelayed({ extractHtmlNow(view) }, 600L)
                                    }
                                }

                                override fun onReceivedSslError(
                                    view: WebView?,
                                    handler: SslErrorHandler?,
                                    error: SslError?
                                ) {
                                    pendingAutoExtract = false
                                    handleLoginWebViewSslError(handler) { msg ->
                                        statusNote = msg
                                    }
                                }

                                override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                                    statusNote = "موتور نمایش صفحه متوقف شد؛ پنجره را ببندید و دوباره باز کنید."
                                    if (view === webViewRef) {
                                        webViewRef = null
                                    }
                                    view?.post { destroyLoginWebViewSafely(view) }
                                    return true
                                }
                            }
                            // Start at dashboard `/` where the real UI LMS login form lives
                            loadUrl(LmsUrlPolicy.OFFICIAL_DASHBOARD_URL)
                            webViewRef = this
                        }
                    }
                )

                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    tonalElevation = NimkatDialogDefaults.TonalElevation,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = statusNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = {
                                    pendingAutoExtract = false
                                    statusNote = "در حال باز کردن صفحه تقویم..."
                                    webViewRef?.loadUrl(LmsUrlPolicy.OFFICIAL_CALENDAR_URL)
                                },
                                shape = NimkatDialogDefaults.ButtonShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Text("رفتن به تقویم")
                            }
                            Button(
                                onClick = {
                                    val wv = webViewRef ?: return@Button
                                    if (currentUrl.contains("/pages/calendar")) {
                                        extractHtmlNow(wv)
                                    } else {
                                        pendingAutoExtract = true
                                        statusNote = "در حال انتقال خودکار به تقویم و استخراج برنامه از همین نشست..."
                                        wv.loadUrl(LmsUrlPolicy.OFFICIAL_CALENDAR_URL)
                                    }
                                },
                                shape = NimkatDialogDefaults.ButtonShape,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                                    .testTag("webview_extract_calendar_button")
                            ) {
                                Text("استخراج برنامه", fontWeight = FontWeight.SemiBold)
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun destroyLoginWebViewSafely(wv: WebView?) {
    if (wv == null) return
    runCatching {
        wv.stopLoading()
        wv.webChromeClient = null
        wv.webViewClient = WebViewClient()
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.destroy()
    }
}

internal fun handleLoginWebViewSslError(
    handler: SslErrorHandler?,
    onSslErrorMessage: (String) -> Unit
) {
    // Strictly refuse invalid TLS certificates; never bypass SSL errors
    handleLoginWebViewSslErrorAction(
        onCancel = { handler?.cancel() },
        onSslErrorMessage = onSslErrorMessage
    )
}

internal fun handleLoginWebViewSslErrorAction(
    onCancel: () -> Unit,
    onSslErrorMessage: (String) -> Unit
) {
    onCancel()
    onSslErrorMessage(LmsSessionClient.SSL_ERROR_MESSAGE_FA)
}

internal fun flushLoginCookiesSafely() {
    runCatching {
        CookieManager.getInstance().flush()
    }
}

internal fun isSessionEntryUrl(url: String): Boolean {
    val lower = url.lowercase()
    return LmsUrlPolicy.isAllowedSessionUrl(url) && (
        lower.contains("/jaam/joinfuture/") ||
            lower.contains("/jaam/joinfast/") ||
            lower.contains("/jaam/testroom") ||
            lower.contains("html5client") ||
            Regex("https://vc\\d*\\.ui\\.ac\\.ir/").containsMatchIn(lower)
        )
}
