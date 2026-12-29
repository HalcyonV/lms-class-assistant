package com.example

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import com.example.session.BbbWebViewConfig
import com.example.session.SessionHeader
import com.example.session.SessionStepStatus
import com.example.session.SessionUiProgress
import com.example.ui.theme.UiLmsAssistantTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage8ViewportAndSlideFitTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private fun resolveProjectFile(relativePath: String): File {
        val candidates = listOf(File(relativePath), File("..", relativePath))
        return candidates.firstOrNull { it.exists() } ?: File(relativePath)
    }

    @Test
    fun `BbbWebViewConfig builds modern mobile Chrome UA without WebView tokens and uses standard viewport`() {
        val defaultUa = BbbWebViewConfig.MOBILE_CHROME_USER_AGENT
        assertTrue(defaultUa.contains("Android"))
        assertTrue(defaultUa.contains("Mobile"))
        assertTrue(defaultUa.contains("Chrome/134.0.0.0"))
        assertTrue(defaultUa.contains("Mobile Safari/537.36"))
        assertFalse(defaultUa.contains("; wv"))
        assertFalse(defaultUa.contains("Version/4.0"))

        val matched136 = BbbWebViewConfig.buildModernMobileChromeUserAgent(
            "Mozilla/5.0 (Linux; Android 15; Pixel 9; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/136.0.7103.125 Mobile Safari/537.36"
        )
        assertTrue(matched136.contains("Chrome/136.0.0.0"))
        assertTrue(matched136.contains("Mobile"))
        assertFalse(matched136.contains("; wv"))
        assertFalse(matched136.contains("Version/4.0"))

        val floored124 = BbbWebViewConfig.buildModernMobileChromeUserAgent(
            "Mozilla/5.0 (Linux; Android 14; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/124.0.6367.82 Mobile Safari/537.36"
        )
        assertTrue(floored124.contains("Chrome/134.0.0.0"))
        assertFalse(floored124.contains("Chrome/124"))

        val nullFallback = BbbWebViewConfig.buildModernMobileChromeUserAgent(null)
        assertEquals(defaultUa, nullFallback)

        // Standard mobile viewport prevents desktop 980px horizontal overflow
        assertFalse(BbbWebViewConfig.USE_WIDE_VIEWPORT)
        assertFalse(BbbWebViewConfig.LOAD_WITH_OVERVIEW_MODE)

        // Desktop helper remains intact for backwards compatibility
        assertTrue(BbbWebViewConfig.DESKTOP_CHROME_USER_AGENT.contains("Windows NT 10.0; Win64; x64"))
        assertTrue(BbbWebViewConfig.buildDesktopChromeUserAgent(null).contains("Chrome/134.0.0.0"))
    }

    @Test
    fun `SessionHeader shows chat toggle button hides fit-slide by default and supports collapse`() {
        var openChatClicks = 0
        var fitSlideClicks = 0
        var toggleCollapseClicks = 0

        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SessionHeader(
                        classTitle = "ریاضی عمومی",
                        isManualMode = false,
                        progress = SessionUiProgress(entryStatus = SessionStepStatus.DONE),
                        showAudioRetry = false,
                        onRetryAudio = {},
                        onStop = {},
                        showRoomActions = true,
                        onOpenChat = { openChatClicks++ },
                        onFitSlide = { fitSlideClicks++ },
                        isCollapsed = false,
                        onToggleCollapse = { toggleCollapseClicks++ }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("open_bbb_chat_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("fit_bbb_slide_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("session_step_status_row").assertIsDisplayed()
        composeTestRule.onNodeWithTag("session_header_toggle_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, openChatClicks)
        assertEquals(0, fitSlideClicks)
        assertEquals(1, toggleCollapseClicks)
    }

    @Test
    fun `SessionHeader collapsed mode hides status row while keeping stop and chat toggle and updates chat description`() {
        var openChatClicks = 0
        var toggleCollapseClicks = 0

        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SessionHeader(
                        classTitle = "ریاضی عمومی",
                        isManualMode = false,
                        progress = SessionUiProgress(entryStatus = SessionStepStatus.DONE),
                        showAudioRetry = false,
                        onRetryAudio = {},
                        onStop = {},
                        showRoomActions = true,
                        onOpenChat = { openChatClicks++ },
                        isCollapsed = true,
                        onToggleCollapse = { toggleCollapseClicks++ },
                        isChatOpen = true
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("session_step_status_row").assertDoesNotExist()
        composeTestRule.onNodeWithTag("session_stop_button").assertIsDisplayed()
        composeTestRule.onNodeWithTag("open_bbb_chat_button").assertIsDisplayed().performClick()
        composeTestRule.onNodeWithTag("session_header_toggle_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        assertEquals(1, openChatClicks)
        assertEquals(1, toggleCollapseClicks)
    }

    @Test
    fun `SessionHeader hides room action buttons when showRoomActions is false`() {
        composeTestRule.setContent {
            UiLmsAssistantTheme(darkTheme = false) {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    SessionHeader(
                        classTitle = "ریاضی عمومی",
                        isManualMode = false,
                        progress = SessionUiProgress(entryStatus = SessionStepStatus.IN_PROGRESS),
                        showAudioRetry = false,
                        onRetryAudio = {},
                        onStop = {},
                        showRoomActions = false
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("open_bbb_chat_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("fit_bbb_slide_button").assertDoesNotExist()
    }

    @Test
    fun `SessionActivity wires mobile UA standard viewport and removes automatic fitBbbSlideNow calls while keeping manual helper`() {
        val src = resolveProjectFile("app/src/main/java/com/example/session/SessionActivity.kt").readText()

        // WebView mobile UA & standard viewport
        assertTrue(src.contains("useWideViewPort = BbbWebViewConfig.USE_WIDE_VIEWPORT"))
        assertTrue(src.contains("loadWithOverviewMode = BbbWebViewConfig.LOAD_WITH_OVERVIEW_MODE"))
        assertTrue(src.contains("BbbWebViewConfig.buildModernMobileChromeUserAgent(userAgentString)"))

        // Automatic entry trigger removed
        assertFalse(src.contains("slideFitOnEntryDone"))

        // Modal dismissal automatic triggers removed
        val dismissStart = src.indexOf("private fun dismissSessionDetailsAndVerify(")
        val dismissEnd = src.indexOf("override fun onConfigurationChanged(")
        val dismissBody = src.substring(dismissStart, dismissEnd)
        assertEquals(0, Regex("fitBbbSlideNow\\(").findAll(dismissBody).count())

        // Rotation automatic trigger removed
        val rotStart = src.indexOf("override fun onConfigurationChanged(")
        val rotEnd = src.indexOf("private fun openBbbChatNow(")
        val rotBody = src.substring(rotStart, rotEnd)
        assertFalse(rotBody.contains("fitBbbSlideNow("))

        // Message send automatic trigger removed
        val sendStart = src.indexOf("private suspend fun sendMessageViaOpenChat(")
        val sendEnd = src.indexOf("private fun sendAutoMessageWithPanelOpen(")
        val sendBody = src.substring(sendStart, sendEnd)
        assertFalse(sendBody.contains("fitBbbSlideNow("))

        // Manual helper and header wiring preserved
        assertTrue(src.contains("internal fun fitBbbSlideNow("))
        assertTrue(src.contains("showRoomActions = progress.entryStatus == SessionStepStatus.DONE"))
        assertTrue(src.contains("onOpenChat = { openBbbChatNow() }"))
        assertTrue(src.contains("onFitSlide = { fitBbbSlideNow(userTriggered = true) }"))
        assertTrue(src.contains("showFitSlideButton = false"))

        // AndroidManifest handles rotation cleanly via configChanges
        val manifest = resolveProjectFile("app/src/main/AndroidManifest.xml").readText()
        assertTrue(manifest.contains("orientation|screenSize|keyboardHidden"))
    }
}
