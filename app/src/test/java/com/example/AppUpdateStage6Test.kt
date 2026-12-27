package com.example

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.example.data.SettingsStore
import com.example.domain.AppUpdateBannerState
import com.example.domain.AppUpdateConfig
import com.example.domain.AppUpdatePolicy
import com.example.domain.RemoteVersionInfo
import com.example.domain.UpdateBannerKind
import com.example.network.AppUpdateCheckResult
import com.example.network.AppUpdateChecker
import com.example.ui.AppUpdateBanner
import com.example.ui.theme.UiLmsAssistantTheme
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class AppUpdateStage6Test {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val testVersionUrl = "https://halcyonv.github.io/lms-class-assistant/example-version.json"

    private fun clientReturning(
        code: Int = 200,
        body: String = "",
        throwError: IOException? = null,
        onRequest: (Request) -> Unit = {}
    ): OkHttpClient {
        return OkHttpClient.Builder()
            .addInterceptor { chain ->
                val req = chain.request()
                onRequest(req)
                if (throwError != null) throw throwError
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code in 200..299) "OK" else "Error")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
    }

    @Test
    fun `newer equal and older versions compare strictly by numeric versionCode`() {
        val newerLowerString = RemoteVersionInfo(
            versionCode = 13,
            minSupportedVersionCode = 10,
            versionName = "1.0" // intentionally smaller string than "7.5"
        )
        val equalHigherString = RemoteVersionInfo(
            versionCode = 12,
            minSupportedVersionCode = 10,
            versionName = "99.9" // intentionally larger string than "7.5"
        )
        val olderHigherString = RemoteVersionInfo(
            versionCode = 11,
            minSupportedVersionCode = 9,
            versionName = "100.0"
        )

        val newerState = AppUpdatePolicy.evaluate(
            currentVersionCode = 12,
            remote = newerLowerString,
            dismissedVersionCode = 0
        )
        assertEquals(UpdateBannerKind.OPTIONAL, newerState.kind)
        assertEquals(13, newerState.remoteVersionCode)

        val equalState = AppUpdatePolicy.evaluate(
            currentVersionCode = 12,
            remote = equalHigherString,
            dismissedVersionCode = 0
        )
        assertEquals(UpdateBannerKind.NONE, equalState.kind)

        val olderState = AppUpdatePolicy.evaluate(
            currentVersionCode = 12,
            remote = olderHigherString,
            dismissedVersionCode = 0
        )
        assertEquals(UpdateBannerKind.NONE, olderState.kind)
    }

    @Test
    fun `minSupportedVersionCode triggers required update even if an optional version was dismissed`() {
        val remote = RemoteVersionInfo(
            versionCode = 15,
            minSupportedVersionCode = 14,
            versionName = "8.0"
        )
        val state = AppUpdatePolicy.evaluate(
            currentVersionCode = 12,
            remote = remote,
            dismissedVersionCode = 15
        )
        assertEquals(UpdateBannerKind.REQUIRED, state.kind)
        assertEquals(14, state.minSupportedVersionCode)
        assertEquals(AppUpdateConfig.DOWNLOAD_PAGE_URL, state.downloadUrl)
    }

    @Test
    fun `dismissing hides same versionCode and reappears for a newer versionCode`() {
        val v13 = RemoteVersionInfo(versionCode = 13, minSupportedVersionCode = 10)
        val v14 = RemoteVersionInfo(versionCode = 14, minSupportedVersionCode = 10)

        assertEquals(
            UpdateBannerKind.NONE,
            AppUpdatePolicy.evaluate(currentVersionCode = 12, remote = v13, dismissedVersionCode = 13).kind
        )
        assertEquals(
            UpdateBannerKind.OPTIONAL,
            AppUpdatePolicy.evaluate(currentVersionCode = 12, remote = v14, dismissedVersionCode = 13).kind
        )
    }

    @Test
    fun `dismissed update versionCode persists in SettingsStore`() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val store = SettingsStore(context)
        store.setDismissedUpdateVersionCode(13)
        assertEquals(13, store.getDismissedUpdateVersionCode())
    }

    @Test
    fun `checker enforces anti-cache query param headers force network and short timeouts`() = runTest {
        var capturedRequest: Request? = null
        val client = clientReturning(
            body = """{"versionCode":13,"minSupportedVersionCode":10,"versionName":"7.6"}""",
            onRequest = { capturedRequest = it }
        )
        val fixedTime = 1_760_123_456_789L
        val checker = AppUpdateChecker(
            baseClient = client,
            versionUrl = testVersionUrl,
            nowProvider = { fixedTime }
        )

        assertNull("Disk cache must be disabled", checker.client.cache)
        assertEquals(5_000, checker.client.connectTimeoutMillis)
        assertEquals(5_000, checker.client.readTimeoutMillis)
        assertEquals(5_000, checker.client.writeTimeoutMillis)
        assertEquals(6_000, checker.client.callTimeoutMillis)

        val result = checker.checkForUpdate()
        assertTrue(result is AppUpdateCheckResult.Available)
        val available = (result as AppUpdateCheckResult.Available).info
        assertEquals(13, available.versionCode)
        assertEquals(10, available.minSupportedVersionCode)
        assertEquals("7.6", available.versionName)

        val req = capturedRequest
        assertNotNull(req)
        assertTrue(req!!.url.isHttps)
        assertEquals(fixedTime.toString(), req.url.queryParameter("ts"))
        assertEquals("no-cache, no-store, max-age=0", req.header("Cache-Control"))
        assertEquals("no-cache", req.header("Pragma"))
        assertTrue(req.cacheControl.noCache)
    }

    @Test
    fun `invalid json non-numeric versionCode http error and network failures return Failed safely`() = runTest {
        val badPayloads = listOf(
            "",
            "not-json",
            """{}""",
            """{"versionCode":"13","minSupportedVersionCode":10}""",
            """{"versionCode":13.5,"minSupportedVersionCode":10}""",
            """{"versionCode":true,"minSupportedVersionCode":10}""",
            """{"versionCode":0,"minSupportedVersionCode":0}""",
            """{"versionCode":-3,"minSupportedVersionCode":0}""",
            """{"versionCode":13,"minSupportedVersionCode":"10"}""",
            """{"versionCode":13,"minSupportedVersionCode":-1}"""
        )
        for (payload in badPayloads) {
            assertNull("Expected invalid JSON rejected: $payload", AppUpdatePolicy.parseVersionJson(payload))
            val checker = AppUpdateChecker(
                baseClient = clientReturning(code = 200, body = payload),
                versionUrl = testVersionUrl
            )
            assertEquals(AppUpdateCheckResult.Failed, checker.checkForUpdate())
        }

        val serverErrorChecker = AppUpdateChecker(
            baseClient = clientReturning(code = 500, body = """{"versionCode":99}"""),
            versionUrl = testVersionUrl
        )
        assertEquals(AppUpdateCheckResult.Failed, serverErrorChecker.checkForUpdate())

        val networkErrorChecker = AppUpdateChecker(
            baseClient = clientReturning(throwError = IOException("timeout")),
            versionUrl = testVersionUrl
        )
        assertEquals(AppUpdateCheckResult.Failed, networkErrorChecker.checkForUpdate())

        val insecureUrlChecker = AppUpdateChecker(
            baseClient = clientReturning(code = 200, body = """{"versionCode":99}"""),
            versionUrl = "http://halcyonv.github.io/lms-class-assistant/version.json"
        )
        assertEquals(AppUpdateCheckResult.Failed, insecureUrlChecker.checkForUpdate())

        var unconfiguredCalled = false
        val unconfiguredChecker = AppUpdateChecker(
            baseClient = clientReturning(onRequest = { unconfiguredCalled = true }),
            versionUrl = ""
        )
        assertEquals(AppUpdateCheckResult.Unconfigured, unconfiguredChecker.checkForUpdate())
        assertFalse("Blank URL must never issue a guessed request", unconfiguredCalled)
    }

    @Test
    fun `download url strictly targets official repo or falls back and manifest lacks install permission`() {
        assertEquals(
            AppUpdateConfig.DOWNLOAD_PAGE_URL,
            AppUpdatePolicy.resolveSafeDownloadUrl(null)
        )
        assertEquals(
            AppUpdateConfig.DOWNLOAD_PAGE_URL,
            AppUpdatePolicy.resolveSafeDownloadUrl("https://evil.example.com/fake.apk")
        )
        assertEquals(
            AppUpdateConfig.DOWNLOAD_PAGE_URL,
            AppUpdatePolicy.resolveSafeDownloadUrl("http://halcyonv.github.io/lms-class-assistant/")
        )
        assertEquals(
            AppUpdateConfig.RELEASES_PAGE_URL,
            AppUpdatePolicy.resolveSafeDownloadUrl(AppUpdateConfig.RELEASES_PAGE_URL)
        )
        assertEquals(
            AppUpdateConfig.DOWNLOAD_PAGE_URL,
            AppUpdatePolicy.resolveSafeDownloadUrl(AppUpdateConfig.DOWNLOAD_PAGE_URL)
        )

        val context = ApplicationProvider.getApplicationContext<Context>()
        @Suppress("DEPRECATION")
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertFalse(
            "REQUEST_INSTALL_PACKAGES must NOT be declared",
            perms.contains("android.permission.REQUEST_INSTALL_PACKAGES")
        )
    }

    @Test
    fun `optional banner shows download and dismiss buttons and triggers callbacks with safe url`() {
        var downloadedUrl: String? = null
        var dismissedVersion: Int? = null
        val state = AppUpdateBannerState(
            kind = UpdateBannerKind.OPTIONAL,
            remoteVersionCode = 13,
            minSupportedVersionCode = 10,
            remoteVersionName = "7.6",
            downloadUrl = AppUpdateConfig.DOWNLOAD_PAGE_URL
        )

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                AppUpdateBanner(
                    state = state,
                    onDownloadClick = { downloadedUrl = it },
                    onDismissClick = { dismissedVersion = it }
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("app_update_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("update_banner_download_button")
            .assertIsDisplayed()
            .assertTextContains("دانلود")
            .performClick()
        assertEquals(AppUpdateConfig.DOWNLOAD_PAGE_URL, downloadedUrl)

        composeTestRule.onNodeWithTag("update_banner_dismiss_button")
            .assertIsDisplayed()
            .assertTextContains("رد کردن")
            .performClick()
        assertEquals(13, dismissedVersion)
    }

    @Test
    fun `required banner shows stronger warning without dismiss button and opens download page`() {
        var downloadedUrl: String? = null
        val state = AppUpdateBannerState(
            kind = UpdateBannerKind.REQUIRED,
            remoteVersionCode = 15,
            minSupportedVersionCode = 14,
            remoteVersionName = "8.0",
            downloadUrl = AppUpdateConfig.DOWNLOAD_PAGE_URL
        )

        composeTestRule.setContent {
            UiLmsAssistantTheme {
                AppUpdateBanner(
                    state = state,
                    onDownloadClick = { downloadedUrl = it },
                    onDismissClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("app_update_banner").assertIsDisplayed()
        composeTestRule.onNodeWithTag("update_banner_title")
            .assertTextContains("ضروری", substring = true)
        composeTestRule.onNodeWithTag("update_banner_message")
            .assertTextContains("پشتیبانی نمی‌شود", substring = true)
        composeTestRule.onNodeWithTag("update_banner_dismiss_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("update_banner_download_button")
            .assertIsDisplayed()
            .assertTextContains("دانلود نسخه جدید")
            .performClick()
        assertEquals(AppUpdateConfig.DOWNLOAD_PAGE_URL, downloadedUrl)
    }

    @Test
    fun `none banner state renders nothing`() {
        composeTestRule.setContent {
            UiLmsAssistantTheme {
                AppUpdateBanner(
                    state = AppUpdateBannerState(kind = UpdateBannerKind.NONE),
                    onDownloadClick = {},
                    onDismissClick = {}
                )
            }
        }
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("app_update_banner").assertDoesNotExist()
    }

    @Test
    fun `default version url is non-empty https and docs version json matches current app`() {
        assertTrue("Default VERSION_INFO_URL must not be blank", AppUpdateConfig.VERSION_INFO_URL.isNotBlank())
        assertTrue("Default VERSION_INFO_URL must be HTTPS", AppUpdatePolicy.isHttpsUrl(AppUpdateConfig.VERSION_INFO_URL))
        assertEquals(
            "https://halcyonv.github.io/lms-class-assistant/version.json",
            AppUpdateConfig.VERSION_INFO_URL
        )

        val defaultRequest = AppUpdateChecker().buildRequest(cacheBustMillis = 1_760_000_000_000L)
        assertNotNull(defaultRequest)
        assertTrue(defaultRequest!!.url.isHttps)
        assertEquals("1760000000000", defaultRequest.url.queryParameter("ts"))
        assertEquals("no-cache, no-store, max-age=0", defaultRequest.header("Cache-Control"))
        assertEquals("no-cache", defaultRequest.header("Pragma"))

        val candidates = listOf(
            java.io.File("../docs/version.json"),
            java.io.File("docs/version.json")
        )
        val versionFile = candidates.firstOrNull { it.isFile }
        assertNotNull("docs/version.json must exist in the repository", versionFile)
        val raw = versionFile!!.readText(Charsets.UTF_8)
        val parsed = AppUpdatePolicy.parseVersionJson(raw)
        assertNotNull("docs/version.json must parse as valid numeric version manifest", parsed)
        assertEquals(BuildConfig.VERSION_CODE, parsed!!.versionCode)
        assertEquals(BuildConfig.VERSION_NAME, parsed.versionName)
        assertTrue(
            "minSupportedVersionCode must be positive and <= current versionCode",
            parsed.minSupportedVersionCode in 1..BuildConfig.VERSION_CODE
        )
        assertEquals(AppUpdateConfig.DOWNLOAD_PAGE_URL, parsed.downloadUrl)
        assertEquals(
            UpdateBannerKind.NONE,
            AppUpdatePolicy.evaluate(BuildConfig.VERSION_CODE, parsed, dismissedVersionCode = 0).kind
        )
    }
}
